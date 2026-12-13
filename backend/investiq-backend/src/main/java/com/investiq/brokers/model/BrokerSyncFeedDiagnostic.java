package com.investiq.brokers.model;

import java.time.Instant;

public record BrokerSyncFeedDiagnostic(
    BrokerSyncFeedStatus status,
    String message,
    Instant attemptedAt,
    Instant completedAt,
    Integer httpStatus,
    Instant retryAt,
    Instant lastSuccessfulAt
) {
}
