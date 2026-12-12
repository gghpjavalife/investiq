package com.investiq.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class AuthenticationStorageScopeTests {
    @Test
    void localPrincipalUsesTheStableLegacyLocalScope() {
        var authentication = new PreAuthenticatedAuthenticationToken(
            "local-user",
            null,
            AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        assertThat(AuthenticationStorageScope.resolve("local", authentication))
            .isEqualTo("local");
    }

    @Test
    void oidcScopeIsStableForIssuerAndSubjectAndDistinctAcrossAccounts() {
        String first = resolve("https://issuer.example", "subject-123");

        assertThat(first).matches("account-[a-f0-9]{64}");
        assertThat(resolve("https://issuer.example", "subject-123")).isEqualTo(first);
        assertThat(resolve("https://issuer.example", "subject-456")).isNotEqualTo(first);
        assertThat(resolve("https://other.example", "subject-123")).isNotEqualTo(first);
        assertThat(first).doesNotContain("subject-123");
    }

    @Test
    void oidcScopeRejectsNonJwtAuthenticatedPrincipals() {
        var authentication = new PreAuthenticatedAuthenticationToken(
            "unverified-client-value",
            null,
            AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        assertThatThrownBy(() -> AuthenticationStorageScope.resolve("oidc", authentication))
            .isInstanceOf(AccessDeniedException.class);
    }

    private String resolve(String issuer, String subject) {
        Jwt jwt = Jwt.withTokenValue("synthetic")
            .header("alg", "RS256")
            .issuer(issuer)
            .subject(subject)
            .build();
        return AuthenticationStorageScope.resolve(
            "oidc",
            new JwtAuthenticationToken(
                jwt,
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                subject
            )
        );
    }
}
