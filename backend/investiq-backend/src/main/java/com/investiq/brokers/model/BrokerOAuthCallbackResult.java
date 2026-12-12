package com.investiq.brokers.model;

public record BrokerOAuthCallbackResult(BrokerId broker, CallbackStatus status) {
    public enum CallbackStatus {
        ACCEPTED_EXCHANGE_DEFERRED,
        REJECTED,
        INVALID_STATE
    }
}
