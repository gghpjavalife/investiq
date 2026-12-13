package com.investiq.settings.model;

public record UserProfileSettingsRequest(
    String name,
    String email,
    String phoneCountry,
    String phoneNationalNumber,
    boolean consentToStoreSensitiveSettings,
    String expectedStorageScope
) {
}
