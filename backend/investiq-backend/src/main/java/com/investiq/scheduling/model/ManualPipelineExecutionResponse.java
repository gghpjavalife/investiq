package com.investiq.scheduling.model;

import java.util.List;

public record ManualPipelineExecutionResponse(
    String runId,
    boolean schedulingEnabled,
    List<JobResult> jobs
) {
    public record JobResult(
        String jobKey,
        String executionId,
        String status,
        int attempt,
        String errorCode
    ) { }
}
