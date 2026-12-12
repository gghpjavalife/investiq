package com.investiq.scheduling.model;

public record ScheduledJobDefinition(
    String jobKey,
    String description,
    boolean enabled,
    String scheduleDescription,
    String timezone,
    int maxAttempts
) {
    public ScheduledJobDefinition {
        if (jobKey == null || jobKey.isBlank()) {
            throw new IllegalArgumentException("Job key must not be blank.");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("Job max attempts must be at least one.");
        }
    }
}
