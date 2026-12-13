package com.investiq.intelligence.dto;

public record AiCredentialSaveRequest(
    String configurationId,
    String providerId,
    char[] apiKey,
    boolean consentToStoreCredentials
) {
}
