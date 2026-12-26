package com.investiq.scheduling.model;

import java.time.Instant;
import java.util.List;

public record LegacyHistoryReconciliationPreflightResponse(
    String runId,
    boolean canExecute,
    String confirmationCode,
    Instant confirmationExpiresAt,
    int verifiedCanonicalMappingCount,
    int mappingsWithLegacyHistory,
    int legacyOnlyCandleCount,
    int additionalCandleCount,
    int existingReconciliationOwnedRecordCount,
    int existingReconciliationOwnedCandleCount,
    List<HistoryConflict> historyConflicts,
    List<ExecutionConflict> activeExecutionConflicts,
    List<String> activeLeaseConflicts,
    ActivePublication activePublication,
    String inputFingerprint,
    List<String> blockingReasons
) {
    public record HistoryConflict(
        String canonicalInstrumentKey,
        String ticker,
        List<String> tradeDates
    ) { }

    public record ExecutionConflict(String jobKey, String executionId) { }

    public record ActivePublication(
        String universeKey,
        String publicationId,
        String status,
        String publishedAt,
        int totalSymbols,
        String contentHash
    ) { }
}
