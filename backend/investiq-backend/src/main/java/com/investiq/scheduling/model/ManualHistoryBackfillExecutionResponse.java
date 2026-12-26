package com.investiq.scheduling.model;

public record ManualHistoryBackfillExecutionResponse(
    String runId,
    String checkpointIdentity,
    String executionId,
    String executionStatus,
    boolean complete,
    int selectedInstrumentCount,
    int providerRequestsThisInvocation,
    int emptyResponsesThisInvocation,
    int candlesAddedThisInvocation,
    int rowsWrittenThisInvocation,
    int remainingProviderRequests,
    String resumeAfterInstrumentKey
) {
}
