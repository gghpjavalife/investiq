package com.investiq.brokers.model;

public record BrokerOAuthCallbackResult(
    BrokerId broker,
    CallbackStatus status,
    String message
) {
    public enum CallbackStatus {
        CONNECTED,
        REJECTED,
        INVALID_STATE
    }
}
