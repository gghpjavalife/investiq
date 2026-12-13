package com.investiq.brokers.model;

public record BrokerConnectionStatusInfo(
    BrokerId broker,
    BrokerConnectionStatus status,
    String message
) {
}
