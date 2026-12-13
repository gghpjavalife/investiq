package com.investiq.brokers.model;

public record BrokerCallbackConfiguration(CallbackStatus status, String url) {
    public enum CallbackStatus {
        AVAILABLE,
        MISSING,
        INVALID,
        NOT_APPLICABLE
    }
}
