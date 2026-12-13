package com.investiq.settings.model;

public record UserProfileSettingsStatus(
    boolean credentialStorageAvailable,
    boolean stored
) {
}
