package com.investiq.security;

public record AuthenticationSessionResponse(
    boolean authenticated,
    String mode,
    String storageScope
) {
}
