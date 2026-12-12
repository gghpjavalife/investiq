package com.investiq.scheduling.model;

import java.util.List;

public record SchedulerStatusResponse(
    boolean enabled,
    String timezone,
    List<JobStatusResponse> jobs,
    String message
) {
}
