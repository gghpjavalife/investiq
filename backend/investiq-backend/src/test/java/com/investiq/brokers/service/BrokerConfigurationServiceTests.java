package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.model.BrokerCallbackConfiguration;
import com.investiq.brokers.model.BrokerConfigurationRequest;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class BrokerConfigurationServiceTests {
    @TempDir
    Path tempDirectory;

    private Path databasePath;
    private byte[] key;
    private LocalEncryptedBrokerCredentialVault vault;
    private BrokerOAuthProperties oauthProperties;
    private BrokerConfigurationService service;
    private VerifiedOwnerScope localOwner;

    @BeforeEach
    void setUp() {
        databasePath = tempDirectory.resolve("broker-configuration.sqlite3");
        key = new byte[32];
        Arrays.fill(key, (byte) 23);
        vault = newVault();
        oauthProperties = new BrokerOAuthProperties();
        service = new BrokerConfigurationService(() -> vault, oauthProperties);
        localOwner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
    }

    @Test
    void explicitConsentAndProviderSpecificFieldsAreRequired() {
        assertThatThrownBy(() -> service.save(
            localOwner,
            BrokerId.UPSTOX,
            new BrokerConfigurationRequest(false, upstoxCredentials())
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Explicit consent");

        assertThatThrownBy(() -> service.save(
            localOwner,
            BrokerId.UPSTOX,
            new BrokerConfigurationRequest(
                true,
                Map.of("api_key", "synthetic-key", "client_secret", "wrong-field")
            )
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("required fields");

        assertThat(vault.metadata(localOwner, BrokerId.UPSTOX).present()).isFalse();
    }

    @Test
    void savesOnlyEncryptedCredentialsAndReportsSafeStatusAcrossRestart() throws Exception {
        var saved = service.save(
            localOwner,
            BrokerId.UPSTOX,
            new BrokerConfigurationRequest(true, upstoxCredentials())
        );

        assertThat(saved.configured()).isTrue();
        assertThat(saved.credentialStorageAvailable()).isTrue();
        assertThat(saved.toString()).doesNotContain("synthetic-upstox");
        assertThat(Files.readString(databasePath, StandardCharsets.ISO_8859_1))
            .doesNotContain("synthetic-upstox");

        LocalEncryptedBrokerCredentialVault restartedVault = newVault();
        BrokerConfigurationService restarted = new BrokerConfigurationService(
            () -> restartedVault
        );
        assertThat(restarted.status(localOwner, BrokerId.UPSTOX).configured()).isTrue();
        try (var stored = restartedVault.load(localOwner, BrokerId.UPSTOX).orElseThrow()) {
            assertThat(new String(stored.credential("config.api_key")))
                .isEqualTo("synthetic-upstox-key");
            assertThat(new String(stored.credential("config.api_secret")))
                .isEqualTo("synthetic-upstox-secret");
        }
    }

    @Test
    void removesOneConfigurationAndWithdrawsConsentAcrossBrokers() throws Exception {
        service.save(localOwner, BrokerId.UPSTOX,
            new BrokerConfigurationRequest(true, upstoxCredentials()));
        service.save(localOwner, BrokerId.DHAN,
            new BrokerConfigurationRequest(true, Map.of(
                "client_id", "synthetic-dhan-client",
                "api_key", "synthetic-dhan-key",
                "api_secret", "synthetic-dhan-secret"
            )));
        BrokerSecret aiCredential = new BrokerSecret(Map.of(
            "api_key", "synthetic-ai-key".toCharArray(),
            "provider_id", "GEMINI".toCharArray()
        ), null);
        vault.store(
            localOwner,
            "AI_PROVIDER:00000000-0000-4000-8000-000000000001",
            aiCredential
        );
        aiCredential.close();
        BrokerSecret profile = new BrokerSecret(Map.of(
            "email", "person@example.com".toCharArray()
        ), null);
        vault.store(localOwner, "USER_PROFILE", profile);
        profile.close();
        assertThat(Files.readString(databasePath, StandardCharsets.ISO_8859_1))
            .doesNotContain("person@example.com");

        assertThat(service.remove(localOwner, BrokerId.UPSTOX).configured()).isFalse();
        var withdrawn = service.withdrawConsent(localOwner);

        assertThat(withdrawn).allSatisfy(status -> assertThat(status.configured()).isFalse());
        assertThat(vault.metadata(localOwner, BrokerId.DHAN).present()).isFalse();
        assertThat(vault.metadata(
            localOwner,
            "AI_PROVIDER:00000000-0000-4000-8000-000000000001"
        ).present()).isFalse();
        assertThat(vault.metadata(localOwner, "USER_PROFILE").present()).isFalse();
    }

    @Test
    void refusesSensitiveConfigurationForSharedAccountScopes() {
        Jwt jwt = Jwt.withTokenValue("synthetic-jwt")
            .header("alg", "RS256")
            .issuer("https://issuer.example")
            .subject("synthetic-owner")
            .build();
        VerifiedOwnerScope sharedOwner = new AuthenticatedOwnerResolver("oidc").resolveScope(
            new JwtAuthenticationToken(
                jwt,
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                "synthetic-owner"
            )
        );

        assertThatThrownBy(() -> service.save(
            sharedOwner,
            BrokerId.UPSTOX,
            new BrokerConfigurationRequest(true, upstoxCredentials())
        )).isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("only in local mode");
    }

    @Test
    void reportsCallbackReadinessOnlyForBrokersThatUseCallbacks() {
        String upstoxCallback =
            "http://127.0.0.1:8080/api/v1/brokers/UPSTOX/oauth/callback";
        String dhanCallback =
            "https://dhan.example/api/v1/brokers/DHAN/oauth/callback";
        oauthProperties.getUpstox().setRedirectUri(upstoxCallback);
        oauthProperties.getDhan().setRedirectUri(dhanCallback);

        var statuses = service.statuses(localOwner);
        var upstox = statuses.stream()
            .filter(status -> status.broker() == BrokerId.UPSTOX)
            .findFirst()
            .orElseThrow();
        var zerodha = statuses.stream()
            .filter(status -> status.broker() == BrokerId.ZERODHA)
            .findFirst()
            .orElseThrow();
        var angelOne = statuses.stream()
            .filter(status -> status.broker() == BrokerId.ANGEL_ONE)
            .findFirst()
            .orElseThrow();
        var dhan = statuses.stream()
            .filter(status -> status.broker() == BrokerId.DHAN)
            .findFirst()
            .orElseThrow();

        assertThat(upstox.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.AVAILABLE);
        assertThat(upstox.callbackUrl()).isEqualTo(upstoxCallback);
        assertThat(zerodha.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.MISSING);
        assertThat(zerodha.callbackUrl()).isNull();
        assertThat(angelOne.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.NOT_APPLICABLE);
        assertThat(angelOne.callbackUrl()).isNull();
        assertThat(dhan.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.AVAILABLE);
        assertThat(dhan.callbackUrl()).isEqualTo(dhanCallback);
    }

    @Test
    void bindsLocalUpstoxCallbackIntoTheSafeConfigurationStatus() throws IOException {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(
        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME
        );
        environment.getPropertySources().remove(
        StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME
        );
        environment.getPropertySources().addFirst(
        new YamlPropertySourceLoader()
            .load(
                "application-local",
                new ClassPathResource("application-local.yml")
            )
            .get(0)
        );
        BrokerOAuthProperties localProperties = Binder.get(environment)
        .bind("investiq.brokers.oauth", BrokerOAuthProperties.class)
        .get();
        BrokerConfigurationService configuredService =
        new BrokerConfigurationService(() -> vault, localProperties);

        var status = configuredService.status(localOwner, BrokerId.UPSTOX);

        assertThat(status.callbackStatus())
        .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.AVAILABLE);
        assertThat(status.callbackUrl()).isEqualTo(
        "http://127.0.0.1:8080/api/v1/brokers/UPSTOX/oauth/callback"
        );
    }

    @Test
    void rejectsIncorrectBrokerCallbackPathCase() {
        oauthProperties.getZerodha().setRedirectUri(
            "https://kite.example/api/v1/brokers/zerodha/oauth/callback"
        );

        var status = service.status(localOwner, BrokerId.ZERODHA);

        assertThat(status.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.INVALID);
        assertThat(status.callbackUrl()).isNull();
    }

    @Test
    void rejectsCallbackPortsOutsideTheTcpRange() {
        oauthProperties.getZerodha().setRedirectUri(
            "https://kite.example:65536/api/v1/brokers/ZERODHA/oauth/callback"
        );

        var status = service.status(localOwner, BrokerId.ZERODHA);

        assertThat(status.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.INVALID);
        assertThat(status.callbackUrl()).isNull();
    }

    @Test
    void neverReturnsCallbackUrisContainingCredentialsOrQueryParameters() {
        String sensitiveCallback =
            "https://user:synthetic-secret@example.test"
                + "/api/v1/brokers/DHAN/oauth/callback?access_token=synthetic-token";
        oauthProperties.getDhan().setRedirectUri(sensitiveCallback);

        var status = service.status(localOwner, BrokerId.DHAN);

        assertThat(status.callbackStatus())
            .isEqualTo(BrokerCallbackConfiguration.CallbackStatus.INVALID);
        assertThat(status.callbackUrl()).isNull();
        assertThat(status.toString())
            .doesNotContain("synthetic-secret")
            .doesNotContain("synthetic-token");
    }

    private LocalEncryptedBrokerCredentialVault newVault() {
        return new LocalEncryptedBrokerCredentialVault(
            databasePath,
            new AesGcmCredentialCipher(
                java.util.Base64.getEncoder().encodeToString(key),
                new SecureRandom()
            ),
            java.time.Clock.systemUTC()
        );
    }

    private Map<String, String> upstoxCredentials() {
        return Map.of(
            "api_key", "synthetic-upstox-key",
            "api_secret", "synthetic-upstox-secret"
        );
    }
}
