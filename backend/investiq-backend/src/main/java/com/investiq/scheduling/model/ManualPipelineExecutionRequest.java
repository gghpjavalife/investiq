package com.investiq.scheduling.model;

import java.util.List;

public record ManualPipelineExecutionRequest(
    String runId,
    List<String> jobKeys,
    List<String> instrumentKeys
) {
    public ManualPipelineExecutionRequest(String runId, List<String> jobKeys) {
        this(runId, jobKeys, null);
    }
}
