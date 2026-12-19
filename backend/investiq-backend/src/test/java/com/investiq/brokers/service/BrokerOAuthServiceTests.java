package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.investiq.brokers.model.BrokerConnectionStatus;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult.CallbackStatus;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

class BrokerOAuthServiceTests {
    private static final Instant START = Instant.parse("2026-12-13T10:00:00Z");

    @TempDir
    Path tempDirectory;

    private MutableClock clock;
    private BrokerOAuthProperties properties;
    private MockRestServiceServer server;
    private BrokerOAuthProviderClient providers;
    private LocalEncryptedBrokerCredentialVault vault;
    private BrokerOAuthService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(START);
        properties = new BrokerOAuthProperties();
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        providers = new BrokerOAuthProviderClient(builder.build(), properties, clock);
        vault = new LocalEncryptedBrokerCredentialVault(
            tempDirectory.resolve("oauth-vault.sqlite3"),
            new AesGcmCredentialCipher(
                Base64.getEncoder().encodeToString(testKey()),
                new SecureRandom()
            ),
            clock
        );
        service = new BrokerOAuthService(
            new InMemoryBrokerOAuthStateRepository(),
            providers,
            vault,
            clock,
            new SecureRandom()
        );
    }

    @Test
    void upstoxCallbackExchangesAndStoresTokensForTheVerifiedOwner() {
        configureUpstox();
        server.expect(requestTo("https://mock.upstox/token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "grant_type=authorization_code"
            )))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "client_secret=server-secret"
            )))
            .andRespond(withSuccess(
                """
                    {"access_token":"synthetic-upstox-access",
                     "refresh_token":"synthetic-upstox-refresh",
                     "expires_in":3600}
                    """,
                MediaType.APPLICATION_JSON
            ));

        VerifiedOwnerScope owner = owner("owner-a");
        var initiation = service.initiate(BrokerId.UPSTOX, owner, true);
        String state = UriComponentsBuilder.fromUriString(initiation.authorizationUrl())
            .build()
            .getQueryParams()
            .getFirst("state");

        var result = service.complete(
            BrokerId.UPSTOX,
            owner,
            state,
            "synthetic-authorization-code",
            null,
            null,
            null,
            null
        );

        assertThat(result.status()).isEqualTo(CallbackStatus.CONNECTED);
        assertThat(result.message()).doesNotContain("synthetic-upstox");
        assertThat(service.connectionStatus(owner, BrokerId.UPSTOX).status())
            .isEqualTo(BrokerConnectionStatus.CONNECTED);
        assertThat(service.connectionStatus(owner("owner-b"), BrokerId.UPSTOX).status())
            .isEqualTo(BrokerConnectionStatus.DISCONNECTED);
        try (var stored = vault.load(owner, BrokerId.UPSTOX).orElseThrow()) {
            assertThat(new String(stored.credential("access_token")))
                .isEqualTo("synthetic-upstox-access");
            assertThat(new String(stored.credential("refresh_token")))
                .isEqualTo("synthetic-upstox-refresh");
        }
        server.verify();
    }

    @Test
    void fingerprintsOnlyAnUnexpiredVaultTokenWithoutRefreshingIt() throws Exception {
        VerifiedOwnerScope owner = owner("owner-a");
        char[] token = "synthetic-cached-access".toCharArray();
        try (var secret = new BrokerCredentialVault.BrokerSecret(
            Map.of(
                "access_token", token,
                "access_token_expires_at", START.plusSeconds(3600).toString().toCharArray()
            ),
            null
        )) {
            vault.store(owner, BrokerId.UPSTOX, secret);
        } finally {
            Arrays.fill(token, '\0');
        }

        assertThat(service.cachedAccessTokenFingerprint(owner, BrokerId.UPSTOX))
            .contains(sha256Hex("synthetic-cached-access"));
        server.verify();
    }

    @Test
    void doesNotUseOrRefreshAnExpiredVaultTokenForCacheIdentity() {
        VerifiedOwnerScope owner = owner("owner-a");
        char[] token = "synthetic-expired-access".toCharArray();
        try (var secret = new BrokerCredentialVault.BrokerSecret(
            Map.of(
                "access_token", token,
                "access_token_expires_at", START.minusSeconds(1).toString().toCharArray()
            ),
            null
        )) {
            vault.store(owner, BrokerId.UPSTOX, secret);
        } finally {
            Arrays.fill(token, '\0');
        }

        assertThat(service.cachedAccessTokenFingerprint(owner, BrokerId.UPSTOX)).isEmpty();
        server.verify();
    }

    @Test
    void userSettingsCredentialsDriveOAuthAndRemainAfterDisconnect() {
        var upstox = properties.getUpstox();
        upstox.setRedirectUri(
            "https://app.example/api/v1/brokers/UPSTOX/oauth/callback"
        );
        upstox.setAuthorizationUri("https://mock.upstox/authorize");
        upstox.setTokenUri("https://mock.upstox/token");
        VerifiedOwnerScope owner = localOwner();
        BrokerConfigurationService configuration = new BrokerConfigurationService(
            () -> vault
        );
        configuration.save(
            owner,
            BrokerId.UPSTOX,
            new com.investiq.brokers.model.BrokerConfigurationRequest(
                true,
                Map.of(
                    "api_key", "synthetic-settings-client",
                    "api_secret", "synthetic-settings-secret"
                )
            )
        );
        server.expect(requestTo("https://mock.upstox/token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "client_secret=synthetic-settings-secret"
            )))
            .andRespond(withSuccess(
                """
                    {"access_token":"synthetic-settings-access",
                     "refresh_token":"synthetic-settings-refresh",
                     "expires_in":3600}
                    """,
                MediaType.APPLICATION_JSON
            ));

        var initiation = service.initiate(BrokerId.UPSTOX, owner, true);
        assertThat(initiation.authorizationUrl())
            .contains("client_id=synthetic-settings-client");
        var result = service.complete(
            BrokerId.UPSTOX,
            owner,
            queryValue(initiation.authorizationUrl(), "state"),
            "synthetic-settings-code",
            null,
            null,
            null,
            null
        );

        assertThat(result.status()).isEqualTo(CallbackStatus.CONNECTED);
        assertThat(configuration.status(owner, BrokerId.UPSTOX).configured()).isTrue();
        service.disconnect(owner, BrokerId.UPSTOX);
        assertThat(configuration.status(owner, BrokerId.UPSTOX).configured()).isTrue();
        assertThat(service.connectionStatus(owner, BrokerId.UPSTOX).status())
            .isEqualTo(BrokerConnectionStatus.DISCONNECTED);
        server.verify();
    }

    @Test
    void oauthStateIsOwnerBoundExpiringAndSingleUse() {
        configureUpstox();
        VerifiedOwnerScope ownerA = owner("owner-a");
        var initiation = service.initiate(BrokerId.UPSTOX, ownerA, true);
        String state = queryValue(initiation.authorizationUrl(), "state");

        assertThat(service.complete(
            BrokerId.UPSTOX, owner("owner-b"), state, "code", null, null, null, null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);

        clock.advanceSeconds(301);
        assertThat(service.complete(
            BrokerId.UPSTOX, ownerA, state, "code", null, null, null, null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
        assertThat(vault.metadata(ownerA, BrokerId.UPSTOX).present()).isFalse();
    }

    @Test
    void wrongOwnerCannotConsumeStateAndSuccessfulStateCannotBeReplayed() {
        configureUpstox();
        server.expect(requestTo("https://mock.upstox/token"))
            .andRespond(withSuccess(
                """
                    {"access_token":"synthetic-access","expires_in":3600}
                    """,
                MediaType.APPLICATION_JSON
            ));

        VerifiedOwnerScope ownerA = owner("owner-a");
        var initiation = service.initiate(BrokerId.UPSTOX, ownerA, true);
        String state = queryValue(initiation.authorizationUrl(), "state");

        assertThat(service.complete(
            BrokerId.UPSTOX, owner("owner-b"), state, "code", null, null, null, null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
        assertThat(service.complete(
            BrokerId.UPSTOX, ownerA, state, "code", null, null, null, null
        ).status()).isEqualTo(CallbackStatus.CONNECTED);
        assertThat(service.complete(
            BrokerId.UPSTOX, ownerA, state, "code", null, null, null, null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);

        server.verify();
    }

    @Test
    void failedTokenExchangeReturnsSafeDiagnosticAndStoresNothing() {
        configureUpstox();
        server.expect(requestTo("https://mock.upstox/token"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"synthetic-secret-response\"}"));

        VerifiedOwnerScope owner = owner("owner-a");
        var initiation = service.initiate(BrokerId.UPSTOX, owner, true);
        var result = service.complete(
            BrokerId.UPSTOX,
            owner,
            queryValue(initiation.authorizationUrl(), "state"),
            "synthetic-code",
            null,
            null,
            null,
            null
        );

        assertThat(result.status()).isEqualTo(CallbackStatus.REJECTED);
        assertThat(result.message()).doesNotContain("synthetic-secret-response");
        assertThat(vault.metadata(owner, BrokerId.UPSTOX).present()).isFalse();
        server.verify();
    }

    @Test
    void zerodhaRefreshesExpiredAccessTokenAndDisconnectsLocallyAndRemotely() {
        configureZerodha();
        server.expect(requestTo("https://mock.kite/session/token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Kite-Version", "3"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "request_token=synthetic-request-token"
            )))
            .andRespond(withSuccess(
                """
                    {"status":"success","data":{"access_token":"synthetic-old-access",
                    "refresh_token":"synthetic-refresh","expires_in":1}}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.kite/session/refresh_token"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "refresh_token=synthetic-refresh"
            )))
            .andRespond(withSuccess(
                """
                    {"status":"success","data":{"access_token":"synthetic-new-access",
                    "expires_in":3600}}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo(org.hamcrest.Matchers.containsString(
                "https://mock.kite/session/token?api_key=synthetic-client"
                    + "&access_token=synthetic-new-access"
            )))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(withSuccess(
                "{\"status\":\"success\",\"data\":true}",
                MediaType.APPLICATION_JSON
            ));

        VerifiedOwnerScope owner = owner("owner-a");
        var initiation = service.initiate(BrokerId.ZERODHA, owner, true);
        String redirectParams = UriUtils.decode(
            queryValue(initiation.authorizationUrl(), "redirect_params"),
            StandardCharsets.UTF_8
        );
        assertThat(redirectParams).startsWith("state=");
        String state = UriComponentsBuilder.newInstance()
            .query(redirectParams)
            .build()
            .getQueryParams()
            .getFirst("state");
        assertThat(service.complete(
            BrokerId.ZERODHA,
            owner,
            state,
            null,
            "synthetic-request-token",
            null,
            null,
            "success"
        ).status()).isEqualTo(CallbackStatus.CONNECTED);

        clock.advanceSeconds(2);
        char[] refreshed = service.accessToken(owner, BrokerId.ZERODHA);
        assertThat(new String(refreshed)).isEqualTo("synthetic-new-access");
        Arrays.fill(refreshed, '\0');

        var disconnected = service.disconnect(owner, BrokerId.ZERODHA);
        assertThat(disconnected.status()).isEqualTo(BrokerConnectionStatus.DISCONNECTED);
        assertThat(disconnected.message()).contains("logout was confirmed");
        assertThat(vault.metadata(owner, BrokerId.ZERODHA).present()).isFalse();
        server.verify();
    }

    @Test
    void disconnectDeletesLocalCredentialsWhenRemoteRevocationFailsUnexpectedly() {
        configureZerodha();
        VerifiedOwnerScope owner = owner("owner-a");
        Instant expiry = START.plusSeconds(3600);
        try (var secret = new BrokerCredentialVault.BrokerSecret(
            Map.of(
                "access_token", "synthetic-access".toCharArray(),
                "access_token_expires_at", expiry.toString().toCharArray()
            ),
            expiry
        )) {
            vault.store(owner, BrokerId.ZERODHA, secret);
        }

        BrokerOAuthProviderClient failingRevoker = new BrokerOAuthProviderClient(
            null,
            properties,
            clock
        ) {
            @Override
            boolean revoke(
                BrokerId broker,
                char[] accessToken,
                BrokerCredentialVault.BrokerSecret configuration
            ) {
                throw new IllegalArgumentException("Invalid synthetic revocation endpoint.");
            }
        };
        BrokerOAuthService disconnectService = new BrokerOAuthService(
            new InMemoryBrokerOAuthStateRepository(),
            failingRevoker,
            vault,
            clock,
            new SecureRandom()
        );

        var result = disconnectService.disconnect(owner, BrokerId.ZERODHA);

        assertThat(result.status()).isEqualTo(BrokerConnectionStatus.DISCONNECTED);
        assertThat(result.message()).contains("unconfirmed");
        assertThat(vault.metadata(owner, BrokerId.ZERODHA).present()).isFalse();
    }

    @Test
    void dhanConsentFlowCarriesStateAndValidatesReturnedAccount() {
        configureDhan();
        server.expect(requestTo("https://mock.dhan/app/generate-consent?client_id=synthetic-client"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("app_id", "synthetic-app-id"))
            .andExpect(header("app_secret", "synthetic-app-secret"))
            .andRespond(withSuccess(
                "{\"consentAppId\":\"synthetic-consent-id\"}",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo(
                "https://mock.dhan/app/consumeApp-consent?tokenId=synthetic-token-id"
            ))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(
                """
                    {"accessToken":"synthetic-dhan-access","dhanClientId":"synthetic-client",
                     "expiryTime":"2026-12-14T10:00:00+05:30"}
                    """,
                MediaType.APPLICATION_JSON
            ));

        VerifiedOwnerScope owner = owner("owner-a");
        var initiation = service.initiate(BrokerId.DHAN, owner, true);
        String state = queryValue(initiation.authorizationUrl(), "state");
        assertThat(initiation.authorizationUrl()).contains("synthetic-consent-id");
        assertThat(service.complete(
            BrokerId.DHAN,
            owner,
            state,
            null,
            null,
            "synthetic-token-id",
            null,
            null
        ).status()).isEqualTo(CallbackStatus.CONNECTED);
        assertThat(service.connectionStatus(owner, BrokerId.DHAN).status())
            .isEqualTo(BrokerConnectionStatus.CONNECTED);
        server.verify();
    }

    @Test
    void explicitConsentAndProviderConfigurationAreRequired() {
        VerifiedOwnerScope owner = owner("owner-a");
        assertThatThrownBy(() -> service.initiate(BrokerId.UPSTOX, owner, false))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Explicit consent");
        assertThat(service.initiate(BrokerId.UPSTOX, owner, true).status())
            .isEqualTo(BrokerConnectionStatus.NOT_CONFIGURED);
        assertThat(service.initiate(BrokerId.ANGEL_ONE, owner, true).status())
            .isEqualTo(BrokerConnectionStatus.NOT_CONFIGURED);
        server.verify();
    }

    private void configureUpstox() {
        var config = properties.getUpstox();
        config.setClientId("synthetic-client");
        config.setClientSecret("server-secret");
        config.setRedirectUri("https://app.example/api/v1/brokers/UPSTOX/oauth/callback");
        config.setAuthorizationUri("https://mock.upstox/authorize");
        config.setTokenUri("https://mock.upstox/token");
    }

    private void configureZerodha() {
        var config = properties.getZerodha();
        config.setClientId("synthetic-client");
        config.setClientSecret("server-secret");
        config.setRedirectUri("https://app.example/api/v1/brokers/ZERODHA/oauth/callback");
        config.setAuthorizationUri("https://mock.kite/connect/login");
        config.setTokenUri("https://mock.kite/session/token");
        config.setRefreshUri("https://mock.kite/session/refresh_token");
        config.setRevokeUri("https://mock.kite/session/token");
    }

    private void configureDhan() {
        var config = properties.getDhan();
        config.setClientId("synthetic-client");
        config.setAppId("synthetic-app-id");
        config.setAppSecret("synthetic-app-secret");
        config.setRedirectUri("https://app.example/api/v1/brokers/DHAN/oauth/callback");
        config.setAuthBaseUri("https://mock.dhan");
    }

    private String queryValue(String url, String name) {
        return UriComponentsBuilder.fromUriString(url)
            .build()
            .getQueryParams()
            .getFirst(name);
    }

    private VerifiedOwnerScope owner(String subject) {
        Jwt jwt = Jwt.withTokenValue("synthetic-jwt")
            .header("alg", "RS256")
            .issuer("https://issuer.example")
            .subject(subject)
            .build();
        return new AuthenticatedOwnerResolver("oidc")
            .resolveScope(new JwtAuthenticationToken(
                jwt,
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                subject
            ));
    }

    private String sha256Hex(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))
        );
    }

    private VerifiedOwnerScope localOwner() {
        return new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user",
                "",
                AuthorityUtils.NO_AUTHORITIES
            )
        );
    }

    private byte[] testKey() {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 7);
        return key;
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        void advanceSeconds(long seconds) {
            current = current.plusSeconds(seconds);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}
