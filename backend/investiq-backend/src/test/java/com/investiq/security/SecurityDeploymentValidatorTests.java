package com.investiq.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SecurityDeploymentValidatorTests {
    @Test
    void acceptsLoopbackLocalProfileAndLocalFrontendOrigin() {
        MockEnvironment environment = environment("local")
            .withProperty("server.address", "127.0.0.1")
            .withProperty("investiq.security.mode", "local")
            .withProperty("investiq.security.oidc-enabled", "false");

        assertThatCode(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment()).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnsafeLocalBindingAndNonLocalFrontendOrigin() {
        MockEnvironment wildcardBinding = environment("local")
            .withProperty("server.address", "0.0.0.0")
            .withProperty("investiq.security.mode", "local")
            .withProperty("investiq.security.oidc-enabled", "false");

        assertThatThrownBy(() -> new SecurityDeploymentValidator(wildcardBinding)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("literal loopback address");

        MockEnvironment remoteOrigin = environment("local")
            .withProperty("server.address", "127.0.0.1")
            .withProperty("investiq.security.mode", "local")
            .withProperty("investiq.security.oidc-enabled", "false");
        remoteOrigin.setProperty(
            "investiq.security.allowed-origins[0]",
            "https://investiq.example.com"
        );
        assertThatThrownBy(() -> new SecurityDeploymentValidator(remoteOrigin)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("local security profile");
    }

    @Test
    void sharedProfileRequiresOidcIssuerAndSecureFrontendOrigin() {
        MockEnvironment environment = environment("shared")
            .withProperty("investiq.security.mode", "oidc")
            .withProperty("investiq.security.oidc-enabled", "true")
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri",
                "https://identity.example.com/issuer"
            )
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.audiences[0]",
                "investiq-api"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-id",
                "synthetic-client"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-secret",
                "test-only-secret"
            )
            .withProperty(
                "spring.security.oauth2.client.provider.investiq.issuer-uri",
                "https://identity.example.com/issuer"
            )
            .withProperty(
                "investiq.security.frontend-url",
                "https://investiq.example.com"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.redirect-uri",
                "https://api.investiq.example.com/login/oauth2/code/investiq"
            )
            .withProperty("server.servlet.session.timeout", "30m")
            .withProperty("server.servlet.session.tracking-modes[0]", "cookie")
            .withProperty("server.servlet.session.cookie.secure", "true")
            .withProperty("server.servlet.session.cookie.http-only", "true")
            .withProperty("server.servlet.session.cookie.name", "INVESTIQSESSION")
            .withProperty("server.servlet.session.cookie.path", "/")
            .withProperty("server.servlet.session.cookie.same-site", "Lax")
            .withProperty("investiq.security.session.absolute-timeout", "8h");

        assertThatCode(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment()).doesNotThrowAnyException();

        environment.setProperty(
            "investiq.security.allowed-origins[0]",
            "http://investiq.example.com"
        );
        assertThatThrownBy(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("approved frontend URL");

        MockEnvironment missingIssuer = environment("shared")
            .withProperty("investiq.security.mode", "oidc")
            .withProperty("investiq.security.oidc-enabled", "true");
        assertThatThrownBy(() -> new SecurityDeploymentValidator(missingIssuer)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("HTTPS JWT issuer");

        MockEnvironment missingAudience = environment("shared")
            .withProperty("investiq.security.mode", "oidc")
            .withProperty("investiq.security.oidc-enabled", "true")
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri",
                "https://identity.example.com/issuer"
            );
        assertThatThrownBy(() -> new SecurityDeploymentValidator(missingAudience)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("JWT audience");
    }

    @Test
    void rejectsConflictingSecurityProfiles() {
        MockEnvironment environment = environment("local", "shared")
            .withProperty("server.address", "127.0.0.1")
            .withProperty("investiq.security.mode", "local")
            .withProperty("investiq.security.oidc-enabled", "false");

        assertThatThrownBy(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exactly one supported security profile");
    }

    @Test
    void sharedModeRequiresCookieOnlySessionsAndValidIdleAndAbsoluteLifetimes() {
        assertThatCode(() -> new SecurityDeploymentValidator(sharedOidcEnvironment())
            .validateDeployment()).doesNotThrowAnyException();

        MockEnvironment domainConfigured = sharedOidcEnvironment()
            .withProperty("server.servlet.session.cookie.domain", ".example.com");
        assertThatThrownBy(() -> new SecurityDeploymentValidator(domainConfigured)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cookie-only session settings");

        MockEnvironment urlTracking = sharedOidcEnvironment()
            .withProperty("server.servlet.session.tracking-modes[1]", "url");
        assertThatThrownBy(() -> new SecurityDeploymentValidator(urlTracking)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cookie-only session settings");

        MockEnvironment excessiveIdleTimeout = sharedOidcEnvironment()
            .withProperty("investiq.security.session.absolute-timeout", "20m");
        assertThatThrownBy(() -> new SecurityDeploymentValidator(excessiveIdleTimeout)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idle and absolute lifetime");
    }

    @Test
    void acceptsInsecureOidcTransportOnlyForExplicitLoopbackTestProvider() {
        MockEnvironment loopbackTest = testOidcEnvironment(
            "shared",
            "test",
            "http://127.0.0.1:12345",
            "http://127.0.0.1:4200",
            "http://127.0.0.1:8080/login/oauth2/code/investiq"
        );
        assertThatCode(() -> new SecurityDeploymentValidator(loopbackTest)
            .validateDeployment()).doesNotThrowAnyException();

        loopbackTest.setActiveProfiles("shared");
        assertThatThrownBy(() -> new SecurityDeploymentValidator(loopbackTest)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class);

        MockEnvironment remoteTestIssuer = testOidcEnvironment(
            "shared",
            "test",
            "http://identity.example.test:12345",
            "http://127.0.0.1:4200",
            "http://127.0.0.1:8080/login/oauth2/code/investiq"
        );
        assertThatThrownBy(() -> new SecurityDeploymentValidator(remoteTestIssuer)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class);
    }

    private MockEnvironment testOidcEnvironment(
        String firstProfile,
        String secondProfile,
        String issuer,
        String frontendUrl,
        String redirectUri
    ) {
        return environment(firstProfile, secondProfile)
            .withProperty("investiq.security.mode", "oidc")
            .withProperty("investiq.security.oidc-enabled", "true")
            .withProperty("investiq.security.mock-oidc-enabled", "true")
            .withProperty("investiq.security.allowed-origins[0]", frontendUrl)
            .withProperty("investiq.security.frontend-url", frontendUrl)
            .withProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri", issuer)
            .withProperty("spring.security.oauth2.resourceserver.jwt.audiences[0]", "test-api")
            .withProperty(
                "spring.security.oauth2.client.provider.investiq.issuer-uri",
                issuer
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-id",
                "synthetic-client"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-secret",
                "synthetic-test-secret"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.redirect-uri",
                redirectUri
            )
            .withProperty("server.servlet.session.timeout", "30m")
            .withProperty("server.servlet.session.tracking-modes[0]", "cookie")
            .withProperty("server.servlet.session.cookie.secure", "true")
            .withProperty("server.servlet.session.cookie.http-only", "true")
            .withProperty("server.servlet.session.cookie.name", "INVESTIQSESSION")
            .withProperty("server.servlet.session.cookie.path", "/")
            .withProperty("server.servlet.session.cookie.same-site", "Lax")
            .withProperty("investiq.security.session.absolute-timeout", "8h");
    }

    private MockEnvironment sharedOidcEnvironment() {
        return environment("shared")
            .withProperty("investiq.security.mode", "oidc")
            .withProperty("investiq.security.oidc-enabled", "true")
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri",
                "https://identity.example.com/issuer"
            )
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.audiences[0]",
                "investiq-api"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-id",
                "synthetic-client"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.client-secret",
                "test-only-secret"
            )
            .withProperty(
                "spring.security.oauth2.client.provider.investiq.issuer-uri",
                "https://identity.example.com/issuer"
            )
            .withProperty(
                "investiq.security.frontend-url",
                "https://investiq.example.com"
            )
            .withProperty(
                "spring.security.oauth2.client.registration.investiq.redirect-uri",
                "https://api.investiq.example.com/login/oauth2/code/investiq"
            )
            .withProperty("server.servlet.session.timeout", "30m")
            .withProperty("server.servlet.session.tracking-modes[0]", "cookie")
            .withProperty("server.servlet.session.cookie.secure", "true")
            .withProperty("server.servlet.session.cookie.http-only", "true")
            .withProperty("server.servlet.session.cookie.name", "INVESTIQSESSION")
            .withProperty("server.servlet.session.cookie.path", "/")
            .withProperty("server.servlet.session.cookie.same-site", "Lax")
            .withProperty("investiq.security.session.absolute-timeout", "8h");
    }

    private MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        environment.setProperty(
            "investiq.security.allowed-origins[0]",
            java.util.Arrays.asList(profiles).contains("shared")
                ? "https://investiq.example.com"
                : "http://localhost:4200"
        );
        return environment;
    }
}
