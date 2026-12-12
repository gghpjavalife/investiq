package com.investiq.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(properties = {
    "server.address=127.0.0.1",
    "server.port=0",
    "investiq.security.allowed-origins[0]=https://app.test",
    "investiq.security.frontend-url=https://app.test",
    "spring.security.oauth2.resourceserver.jwt.audiences[0]=investiq-test-api",
    "spring.security.oauth2.client.registration.investiq.redirect-uri=https://api.test/login/oauth2/code/investiq",
    "server.servlet.session.cookie.secure=true",
    "server.servlet.session.cookie.http-only=true",
    "server.servlet.session.cookie.same-site=Lax"
})
@ActiveProfiles({"shared", "test"})
@AutoConfigureMockMvc
@Import(SharedModeBffIntegrationTests.TestEndpoints.class)
class SharedModeBffIntegrationTests {
    private static final Duration ABSOLUTE_SESSION_TIMEOUT = Duration.ofHours(8);
    private static final LoopbackMockOidcProvider PROVIDER;

    static {
        try {
            PROVIDER = new LoopbackMockOidcProvider();
            PROVIDER.start();
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void registerMockProvider(DynamicPropertyRegistry registry) {
        registry.add("investiq.security.mock-oidc-enabled", () -> "true");
        registry.add(
            "spring.security.oauth2.resourceserver.jwt.issuer-uri",
            PROVIDER::issuer
        );
        registry.add(
            "spring.security.oauth2.client.provider.investiq.issuer-uri",
            PROVIDER::issuer
        );
        registry.add(
            "spring.security.oauth2.client.registration.investiq.client-id",
            PROVIDER::clientId
        );
        registry.add(
            "spring.security.oauth2.client.registration.investiq.client-secret",
            PROVIDER::clientSecret
        );
    }

    @AfterAll
    static void stopMockProvider() {
        PROVIDER.close();
    }

    @Test
    void browserBffRequiresLoginAndProtectsStateChangingRequestsWithCsrf() throws Exception {
        mockMvc.perform(get("/api/v1/auth/session"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.authenticated").value(false))
            .andExpect(jsonPath("$.data.mode").value("oidc"));
        mockMvc.perform(get("/api/v1/test/owner/scope"))
            .andExpect(status().isUnauthorized());

        MockHttpSession session = login("account-a");
        mockMvc.perform(get("/api/v1/test/owner/scope").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scope").value(org.hamcrest.Matchers.matchesPattern(
                "account-[a-f0-9]{64}"
            )));
        mockMvc.perform(post("/api/v1/test/owner/mutate").session(session))
            .andExpect(status().isForbidden());

        MvcResult csrfResult = mockMvc.perform(get("/api/v1/auth/csrf").session(session))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn();
        String csrfToken = com.jayway.jsonpath.JsonPath.read(
            csrfResult.getResponse().getContentAsString(),
            "$.data.token"
        );
        mockMvc.perform(post("/api/v1/test/owner/mutate")
                .session(session)
                .header("X-CSRF-TOKEN", csrfToken))
            .andExpect(status().isOk());
    }

    @Test
    void logoutInvalidatesSessionAndSessionEndpointReportsExpiration() throws Exception {
        MockHttpSession session = login("logout-user");
        MvcResult csrfResult = mockMvc.perform(get("/api/v1/auth/csrf").session(session))
            .andExpect(status().isOk())
            .andReturn();
        String csrfToken = com.jayway.jsonpath.JsonPath.read(
            csrfResult.getResponse().getContentAsString(),
            "$.data.token"
        );

        mockMvc.perform(post("/api/v1/auth/logout")
                .session(session)
                .header("X-CSRF-TOKEN", csrfToken))
            .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/auth/session").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.authenticated").value(false));
    }

    @Test
    void rotatesSessionIdAndInvalidatesAuthenticatedSessionAtAbsoluteLifetime() throws Exception {
        LoginAttempt attempt = beginLogin(
            "absolute-timeout-user",
            LoopbackMockOidcProvider.TokenVariant.VALID
        );
        MockHttpSession session = completeLogin(attempt);

        assertThat(session.getId()).isNotEqualTo(attempt.sessionId());
        assertThat(session.getAttribute(OidcSessionLifecycle.AUTHENTICATED_AT_ATTRIBUTE))
            .isInstanceOf(Instant.class);

        session.setAttribute(
            OidcSessionLifecycle.AUTHENTICATED_AT_ATTRIBUTE,
            Instant.now().minus(ABSOLUTE_SESSION_TIMEOUT).minusSeconds(1)
        );
        mockMvc.perform(get("/api/v1/test/owner/scope").session(session))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsUntrustedOriginsAndDoesNotEnableWildcardCredentials() throws Exception {
        mockMvc.perform(options("/api/v1/test/owner/scope")
                .header("Origin", "https://app.test")
                .header("Access-Control-Request-Method", "POST"))
            .andExpect(status().isOk())
            .andExpect(header().string("Access-Control-Allow-Origin", "https://app.test"))
            .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        mockMvc.perform(options("/api/v1/test/owner/scope")
                .header("Origin", "https://untrusted.test")
                .header("Access-Control-Request-Method", "POST"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void separatesVerifiedAccountsAndRejectsInvalidOidcTokens() throws Exception {
        MockHttpSession firstAccount = login("synthetic-account-a");
        String firstScope = storageScope(firstAccount);
        MockHttpSession secondAccount = login("synthetic-account-b");
        String secondScope = storageScope(secondAccount);
        assertThat(firstScope).isNotEqualTo(secondScope);

        assertFailedLogin("bad-issuer", LoopbackMockOidcProvider.TokenVariant.INVALID_ISSUER);
        assertFailedLogin("bad-audience", LoopbackMockOidcProvider.TokenVariant.INVALID_AUDIENCE);
        assertFailedLogin("bad-signature", LoopbackMockOidcProvider.TokenVariant.INVALID_SIGNATURE);
        assertFailedLogin("expired", LoopbackMockOidcProvider.TokenVariant.EXPIRED);
    }

    @Test
    void rejectsAnInvalidAuthorizationState() throws Exception {
        LoginAttempt attempt = beginLogin("state-user", LoopbackMockOidcProvider.TokenVariant.VALID);
        Map<String, String> parameters = queryParameters(attempt.callbackUri());
        mockMvc.perform(get("/login/oauth2/code/investiq")
                .param("code", parameters.get("code"))
                .param("state", parameters.get("state") + "-tampered")
                .session(attempt.session()))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string("Location", "https://app.test?auth=failed"));

        mockMvc.perform(get("/api/v1/auth/session").session(attempt.session()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.authenticated").value(false));
    }

    private void assertFailedLogin(
        String subject,
        LoopbackMockOidcProvider.TokenVariant variant
    ) throws Exception {
        LoginAttempt attempt = beginLogin(subject, variant);
        Map<String, String> parameters = queryParameters(attempt.callbackUri());
        mockMvc.perform(get("/login/oauth2/code/investiq")
                .param("code", parameters.get("code"))
                .param("state", parameters.get("state"))
                .session(attempt.session()))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string("Location", "https://app.test?auth=failed"));
        mockMvc.perform(get("/api/v1/auth/session").session(attempt.session()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.authenticated").value(false));
    }

    private MockHttpSession login(String subject) throws Exception {
        LoginAttempt attempt = beginLogin(subject, LoopbackMockOidcProvider.TokenVariant.VALID);
        MockHttpSession authenticatedSession = completeLogin(attempt);
        assertThat(authenticatedSession.getId()).isNotEqualTo(attempt.sessionId());
        return authenticatedSession;
    }

    private MockHttpSession completeLogin(LoginAttempt attempt) throws Exception {
        Map<String, String> parameters = queryParameters(attempt.callbackUri());
        MvcResult result = mockMvc.perform(get("/login/oauth2/code/investiq")
                .param("code", parameters.get("code"))
                .param("state", parameters.get("state"))
                .session(attempt.session()))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string("Location", "https://app.test"))
            .andReturn();
        MockHttpSession authenticatedSession =
            (MockHttpSession) result.getRequest().getSession(false);
        assertThat(authenticatedSession).isNotNull();
        return authenticatedSession;
    }

    private LoginAttempt beginLogin(
        String subject,
        LoopbackMockOidcProvider.TokenVariant variant
    ) throws Exception {
        PROVIDER.issueAs(subject, variant);
        MvcResult initiation = mockMvc.perform(get("/oauth2/authorization/investiq"))
            .andExpect(status().is3xxRedirection())
            .andReturn();
        MockHttpSession session = (MockHttpSession) initiation.getRequest().getSession(false);
        assertThat(session).isNotNull();
        String sessionId = session.getId();
        String callbackUri = PROVIDER.authorizationCodeCallback(
            initiation.getResponse().getRedirectedUrl()
        );
        return new LoginAttempt(session, sessionId, callbackUri);
    }

    private String storageScope(MockHttpSession session) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/test/owner/scope").session(session))
            .andExpect(status().isOk())
            .andReturn();
        return com.jayway.jsonpath.JsonPath.read(
            result.getResponse().getContentAsString(),
            "$.scope"
        );
    }

    private Map<String, String> queryParameters(String callbackUri) {
        String query = URI.create(callbackUri).getRawQuery();
        return Arrays.stream(query.split("&"))
            .map(parameter -> parameter.split("=", 2))
            .collect(Collectors.toMap(
                parts -> URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                parts -> URLDecoder.decode(parts[1], StandardCharsets.UTF_8)
            ));
    }

    private record LoginAttempt(
        MockHttpSession session,
        String sessionId,
        String callbackUri
    ) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestEndpoints {
        @Bean
        TestOwnerApi testOwnerApi(AuthenticatedOwnerResolver owners) {
            return new TestOwnerApi(owners);
        }
    }

    @RestController
    @RequestMapping("/api/v1/test/owner")
    static class TestOwnerApi {
        private final AuthenticatedOwnerResolver owners;

        TestOwnerApi(AuthenticatedOwnerResolver owners) {
            this.owners = owners;
        }

        @GetMapping("/scope")
        java.util.Map<String, String> scope(
            org.springframework.security.core.Authentication authentication
        ) {
            return java.util.Map.of("scope", owners.resolve(authentication));
        }

        @PostMapping("/mutate")
        java.util.Map<String, String> mutate(
            org.springframework.security.core.Authentication authentication
        ) {
            return java.util.Map.of("scope", owners.resolve(authentication));
        }
    }
}
