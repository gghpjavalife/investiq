package com.investiq.settings.model;

public record UserProfileSettingsResponse(
    String name,
    String email,
    String phoneCountry,
    String phoneNationalNumber,
    boolean credentialStorageAvailable,
    boolean stored
) {
}
