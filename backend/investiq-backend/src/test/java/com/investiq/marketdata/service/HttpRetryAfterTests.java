package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class HttpRetryAfterTests {
    @Test
    void parsesDeltaSecondsAndHttpDates() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        assertThat(HttpRetryAfter.parse("1.25", now))
            .isEqualTo(Duration.ofMillis(1_250));
        assertThat(HttpRetryAfter.parse("Thu, 1 Jan 2026 00:00:10 GMT", now))
            .isEqualTo(Duration.ofSeconds(10));
        assertThat(HttpRetryAfter.parse("Wed, 31 Dec 2025 23:59:59 GMT", now))
            .isZero();
        assertThat(HttpRetryAfter.parse("not-a-date", now)).isNull();
    }
}
