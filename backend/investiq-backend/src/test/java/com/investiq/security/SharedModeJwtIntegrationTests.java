package com.investiq.security;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(properties = {
    "server.address=127.0.0.1",
    "server.port=0",
    "investiq.security.allowed-origins[0]=https://app.test",
    "investiq.security.frontend-url=https://app.test",
    "spring.security.oauth2.resourceserver.jwt.issuer-uri=https://issuer.test",
    "spring.security.oauth2.resourceserver.jwt.audiences[0]=investiq-test-api",
    "spring.security.oauth2.client.registration.investiq.client-id=synthetic-client",
    "spring.security.oauth2.client.registration.investiq.client-secret=synthetic-test-secret",
    "spring.security.oauth2.client.registration.investiq.redirect-uri=https://api.test/login/oauth2/code/investiq",
    "spring.security.oauth2.client.provider.investiq.issuer-uri=https://issuer.test",
    "server.servlet.session.cookie.secure=true",
    "server.servlet.session.cookie.http-only=true",
    "server.servlet.session.cookie.same-site=Lax"
})
@ActiveProfiles("shared")
@AutoConfigureMockMvc
@Import(SharedModeJwtIntegrationTests.TestBeans.class)
class SharedModeJwtIntegrationTests {
    private static final String ISSUER = "https://issuer.test";
    private static final String AUDIENCE = "investiq-test-api";
    private static final String KEY_ID = "investiq-test-only";
    private static final RSAKey SIGNING_KEY;
    private static final RSAKey UNTRUSTED_KEY;
    private static final HttpServer JWK_SERVER;
    private static final ExecutorService JWK_EXECUTOR =
        Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "investiq-test-jwks");
            thread.setDaemon(true);
            return thread;
        });

    static {
        try {
            SIGNING_KEY = createKey();
            UNTRUSTED_KEY = createKey();
            JWK_SERVER = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
                0
            );
            JWK_SERVER.createContext("/jwks", exchange -> {
                byte[] response = new JWKSet(SIGNING_KEY.toPublicJWK())
                    .toString()
                    .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                try (var body = exchange.getResponseBody()) {
                    body.write(response);
                }
            });
            JWK_SERVER.setExecutor(JWK_EXECUTOR);
            JWK_SERVER.start();
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void registerJwkSetUri(DynamicPropertyRegistry registry) {
        registry.add(
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
            () -> "http://127.0.0.1:" + JWK_SERVER.getAddress().getPort() + "/jwks"
        );
    }

    @AfterAll
    static void stopJwkServer() {
        JWK_SERVER.stop(0);
        JWK_EXECUTOR.shutdownNow();
    }

    @Test
    void acceptsValidSignedTokenAndReturnsOpaqueVerifiedAccountScope() throws Exception {
        mockMvc.perform(get("/api/non-browser/test/scope")
                .header("Authorization", "Bearer " + token(
                    SIGNING_KEY,
                    ISSUER,
                    List.of(AUDIENCE),
                    "synthetic-account-a",
                    Instant.now().plusSeconds(300)
                )))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.storageScope")
                .value(matchesPattern("account-[a-f0-9]{64}")))
            .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void rejectsMissingAuthentication() throws Exception {
        mockMvc.perform(get("/api/non-browser/test/scope"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsTokenFromWrongIssuer() throws Exception {
        assertUnauthorized(token(
            SIGNING_KEY,
            "https://untrusted-issuer.test",
            List.of(AUDIENCE),
            "synthetic-account",
            Instant.now().plusSeconds(300)
        ));
    }

    @Test
    void rejectsTokenWithWrongAudience() throws Exception {
        assertUnauthorized(token(
            SIGNING_KEY,
            ISSUER,
            List.of("another-api"),
            "synthetic-account",
            Instant.now().plusSeconds(300)
        ));
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        assertUnauthorized(token(
            SIGNING_KEY,
            ISSUER,
            List.of(AUDIENCE),
            "synthetic-account",
            Instant.now().minusSeconds(300)
        ));
    }

    @Test
    void rejectsInvalidSignature() throws Exception {
        assertUnauthorized(token(
            UNTRUSTED_KEY,
            ISSUER,
            List.of(AUDIENCE),
            "synthetic-account",
            Instant.now().plusSeconds(300)
        ));
    }

    @Test
    void accountScopesDifferForDistinctVerifiedSubjects() throws Exception {
        String scopeA = storageScope("synthetic-account-a");
        String scopeB = storageScope("synthetic-account-b");

        org.assertj.core.api.Assertions.assertThat(scopeA).isNotEqualTo(scopeB);
    }

    private String storageScope(String subject) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/non-browser/test/scope")
                .header("Authorization", "Bearer " + token(
                    SIGNING_KEY,
                    ISSUER,
                    List.of(AUDIENCE),
                    subject,
                    Instant.now().plusSeconds(300)
                )))
            .andExpect(status().isOk())
            .andReturn();
        return com.jayway.jsonpath.JsonPath.read(
            result.getResponse().getContentAsString(),
            "$.storageScope"
        );
    }

    private void assertUnauthorized(String token) throws Exception {
        mockMvc.perform(get("/api/non-browser/test/scope")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isUnauthorized());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            ClientRegistration testClient = ClientRegistration
                .withRegistrationId("investiq")
                .clientId("synthetic-client")
                .clientSecret("synthetic-test-secret")
                .clientAuthenticationMethod(
                    org.springframework.security.oauth2.core.ClientAuthenticationMethod.CLIENT_SECRET_BASIC
                )
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://api.test/login/oauth2/code/investiq")
                .scope("openid")
                .authorizationUri("https://issuer.test/authorize")
                .tokenUri("https://issuer.test/token")
                .userInfoUri("https://issuer.test/userinfo")
                .userNameAttributeName("sub")
                .jwkSetUri("https://issuer.test/jwks")
                .issuerUri("https://issuer.test")
                .clientName("Synthetic test client")
                .build();
            return new InMemoryClientRegistrationRepository(testClient);
        }

        @Bean
        TestMachineApi testMachineApi() {
            return new TestMachineApi();
        }
    }

    @RestController
    @RequestMapping("/api/non-browser/test")
    static class TestMachineApi {
        @GetMapping("/scope")
        public java.util.Map<String, String> scope(Authentication authentication) {
            return java.util.Map.of(
                "storageScope",
                AuthenticationStorageScope.resolve("oidc", authentication)
            );
        }
    }

    private static String token(
        RSAKey signingKey,
        String issuer,
        List<String> audiences,
        String subject,
        Instant expiresAt
    ) {
        JwtEncoder encoder = new NimbusJwtEncoder(
            new ImmutableJWKSet<SecurityContext>(new JWKSet(signingKey))
        );
        Instant now = Instant.now();
        Instant issuedAt = expiresAt.isBefore(now)
            ? expiresAt.minusSeconds(60)
            : now.minusSeconds(1);
        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .subject(subject)
            .audience(audiences)
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256)
            .keyId(KEY_ID)
            .build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static RSAKey createKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
            .privateKey((RSAPrivateKey) pair.getPrivate())
            .keyID(KEY_ID)
            .build();
    }
}
