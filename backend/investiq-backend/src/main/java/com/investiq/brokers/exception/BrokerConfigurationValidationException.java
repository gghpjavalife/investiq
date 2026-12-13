package com.investiq.brokers.exception;

public class BrokerConfigurationValidationException extends IllegalArgumentException {
    public BrokerConfigurationValidationException(String message) {
        super(message);
    }
}
