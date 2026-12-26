package com.investiq.scheduling.model;

import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler;

public record LegacyHistoryReconciliationExecutionResponse(
    String runId,
    String executionId,
    String status,
    LegacyInstrumentHistoryReconciler.ReconciliationResult reconciliation
) { }
