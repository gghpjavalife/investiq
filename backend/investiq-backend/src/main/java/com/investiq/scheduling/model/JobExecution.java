package com.investiq.scheduling.model;

import java.time.Instant;

public record JobExecution(
    String executionId,
    String jobKey,
    String idempotencyKey,
    JobExecutionState state,
    int attempt,
    int maxAttempts,
    Instant startedAt,
    Instant finishedAt,
    String errorCode
) {
}
