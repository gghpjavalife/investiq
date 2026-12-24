package com.investiq.scheduling.service;

import java.time.Duration;

public class RetryableJobException extends RuntimeException {
    private final Duration retryAfter;

    public RetryableJobException(String message) {
        super(message);
        this.retryAfter = null;
    }

    public RetryableJobException(String message, Throwable cause, Duration retryAfter) {
        super(message, cause);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
