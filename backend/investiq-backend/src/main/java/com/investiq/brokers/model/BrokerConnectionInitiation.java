package com.investiq.brokers.model;

public record BrokerConnectionInitiation(
    BrokerId broker,
    BrokerConnectionStatus status,
    BrokerAuthMethod authMethod,
    String authorizationUrl,
    String message
) {
}
