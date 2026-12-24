package com.investiq.marketdata.service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

final class HttpRetryAfter {
    private HttpRetryAfter() { }

    static Duration parse(String value, Instant now) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            double seconds = Double.parseDouble(value.trim());
            if (!Double.isFinite(seconds)) {
                return null;
            }
            return Duration.ofMillis(Math.max(0L, Math.round(seconds * 1_000)));
        } catch (NumberFormatException ignored) {
            try {
                Instant retryAt = ZonedDateTime.parse(
                    value,
                    DateTimeFormatter.RFC_1123_DATE_TIME
                ).toInstant();
                Duration delay = Duration.between(now, retryAt);
                return delay.isNegative() ? Duration.ZERO : delay;
            } catch (DateTimeParseException | ArithmeticException invalidDate) {
                return null;
            }
        }
    }
}
