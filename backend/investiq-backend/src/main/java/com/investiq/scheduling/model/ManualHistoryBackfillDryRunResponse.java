package com.investiq.scheduling.model;

import java.time.LocalDate;

public record ManualHistoryBackfillDryRunResponse(
    String runId,
    LocalDate fromDate,
    LocalDate toDate,
    int selectedInstrumentCount,
    int estimatedProviderRequests,
    int remainingProviderRequests,
    int persistenceBatchSize,
    int expectedPersistenceBatches,
    int maxRequestsPerInvocation,
    int expectedInvocations,
    String checkpointIdentity,
    String checkpointStatus,
    String resumeAfterInstrumentKey
) {
}
