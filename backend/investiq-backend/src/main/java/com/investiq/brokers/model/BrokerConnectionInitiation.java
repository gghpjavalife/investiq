package com.investiq.brokers.model;

public record BrokerConnectionInitiation(
    BrokerId broker,
    BrokerConnectionStatus status,
    BrokerAuthMethod authMethod,
    String state,
    String callbackPath,
    String message
) {
}
