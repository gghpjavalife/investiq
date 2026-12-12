package com.investiq.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

class AuthenticatedOwnerResolverTests {
    @Test
    void derivesStableOwnerFromVerifiedIssuerAndSubjectInsteadOfDisplayName() {
        AuthenticatedOwnerResolver owners = new AuthenticatedOwnerResolver("oidc");

        String firstLogin = owners.resolve(authentication("stable-subject", "name-before"));
        String renamedLogin = owners.resolve(authentication("stable-subject", "name-after"));
        String differentSubject = owners.resolve(authentication("other-subject", "name-before"));

        assertThat(firstLogin).isEqualTo(renamedLogin)
            .matches("account-[a-f0-9]{64}");
        assertThat(firstLogin).isNotEqualTo(differentSubject);
    }

    private OAuth2AuthenticationToken authentication(String subject, String displayName) {
        Instant now = Instant.now();
        OidcIdToken idToken = new OidcIdToken(
            "synthetic-id-token",
            now,
            now.plusSeconds(300),
            Map.of(
                "iss", "https://issuer.example.test",
                "sub", subject,
                "aud", List.of("investiq-client"),
                "preferred_username", displayName
            )
        );
        var principal = new DefaultOidcUser(
            List.of(new SimpleGrantedAuthority("ROLE_USER")),
            idToken,
            "preferred_username"
        );
        return new OAuth2AuthenticationToken(
            principal,
            principal.getAuthorities(),
            "investiq"
        );
    }
}
