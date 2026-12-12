package com.investiq.brokers.exception;

public class BrokerIntegrationUnavailableException extends RuntimeException {
    public BrokerIntegrationUnavailableException() {
        super("Broker integration is not configured in this environment.");
    }
}
