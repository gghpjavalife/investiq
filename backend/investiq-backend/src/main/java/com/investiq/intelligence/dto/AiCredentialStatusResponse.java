package com.investiq.intelligence.dto;

import java.time.Instant;

public record AiCredentialStatusResponse(
    String configurationId,
    String providerId,
    boolean configured,
    boolean credentialStorageAvailable,
    boolean expired,
    Instant expiresAt
) {
}
