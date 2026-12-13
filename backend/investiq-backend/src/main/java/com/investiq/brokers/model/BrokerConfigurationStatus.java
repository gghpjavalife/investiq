package com.investiq.brokers.model;

public record BrokerConfigurationStatus(
    BrokerId broker,
    boolean configured,
    boolean credentialStorageAvailable,
    String message,
    BrokerCallbackConfiguration.CallbackStatus callbackStatus,
    String callbackUrl
) {
}
