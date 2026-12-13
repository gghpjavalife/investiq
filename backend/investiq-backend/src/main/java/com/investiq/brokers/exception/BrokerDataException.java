package com.investiq.brokers.exception;

public class BrokerDataException extends RuntimeException {
    private final Integer httpStatus;
    private final Long retryAfterSeconds;

    public BrokerDataException(String message) {
        this(message, null, null);
    }

    public BrokerDataException(String message, Integer httpStatus, Long retryAfterSeconds) {
        super(message);
        this.httpStatus = httpStatus;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
