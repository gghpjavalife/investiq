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
            );

        assertThatCode(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment()).doesNotThrowAnyException();

        environment.setProperty(
            "investiq.security.allowed-origins[0]",
            "http://investiq.example.com"
        );
        assertThatThrownBy(() -> new SecurityDeploymentValidator(environment)
            .validateDeployment())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("shared security profile");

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
