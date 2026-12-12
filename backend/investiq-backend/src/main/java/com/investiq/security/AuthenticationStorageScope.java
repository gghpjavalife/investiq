package com.investiq.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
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
        if ("oidc".equals(mode)
            && authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            String issuer = jwtAuthentication.getToken().getIssuer() == null
                ? null
                : jwtAuthentication.getToken().getIssuer().toString();
            String subject = jwtAuthentication.getToken().getSubject();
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
