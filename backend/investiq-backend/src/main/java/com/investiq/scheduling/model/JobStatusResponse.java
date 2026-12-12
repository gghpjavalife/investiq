package com.investiq.scheduling.model;

import java.time.Instant;

public record JobStatusResponse(
    String jobKey,
    String description,
    JobExecutionState state,
    boolean enabled,
    String scheduleDescription,
    String timezone,
    int maxAttempts,
    boolean overlapPreventionEnabled,
    boolean idempotencyEnabled,
    Instant lastStartedAt,
    Instant lastFinishedAt,
    int lastAttempt,
    String lastErrorCode
) {
}
