package com.investiq.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
public class AuthenticatedOwnerResolver {
    private final String mode;

    public AuthenticatedOwnerResolver(
        @Value("${investiq.security.mode}") String mode
    ) {
        this.mode = mode;
    }

    public String resolve(Authentication authentication) {
        return AuthenticationStorageScope.resolve(mode, authentication);
    }

    public VerifiedOwnerScope resolveScope(Authentication authentication) {
        return new VerifiedOwnerScope(resolve(authentication));
    }
}
