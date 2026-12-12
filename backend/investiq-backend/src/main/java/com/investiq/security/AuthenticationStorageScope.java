package com.investiq.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

final class AuthenticationStorageScope {
    private AuthenticationStorageScope() {
    }

    static String resolve(String mode, Authentication authentication) {
        if (authentication == null
            || !authentication.isAuthenticated()) {
            throw new AccessDeniedException("An authenticated storage scope is required.");
        }
        if ("local".equals(mode)
            && authentication instanceof PreAuthenticatedAuthenticationToken
            && "local-user".equals(authentication.getName())) {
            return "local";
        }
        if ("oidc".equals(mode)) {
            String issuer = null;
            String subject = null;
            if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
                issuer = jwtAuthentication.getToken().getIssuer() == null
                    ? null
                    : jwtAuthentication.getToken().getIssuer().toString();
                subject = jwtAuthentication.getToken().getSubject();
            } else if (authentication instanceof OAuth2AuthenticationToken oauth2Authentication
                && oauth2Authentication.getPrincipal() instanceof OidcUser oidcUser) {
                issuer = oidcUser.getIdToken().getIssuer() == null
                    ? null
                    : oidcUser.getIdToken().getIssuer().toString();
                subject = oidcUser.getIdToken().getSubject();
            }
            if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
                throw new AccessDeniedException("The verified account identifier is unavailable.");
            }
            return "account-" + digest(issuer + "\u0000" + subject);
        }
        throw new AccessDeniedException("The authenticated storage scope is invalid.");
    }

    private static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
