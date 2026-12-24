package com.investiq.marketdata.service;

import java.time.Duration;

public final class RetryableMarketDataException extends RuntimeException {
    private final Duration retryAfter;

    public RetryableMarketDataException(
        String message,
        Throwable cause,
        Duration retryAfter
    ) {
        super(message, cause);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
