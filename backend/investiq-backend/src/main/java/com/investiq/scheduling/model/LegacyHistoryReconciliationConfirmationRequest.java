package com.investiq.scheduling.model;

public record LegacyHistoryReconciliationConfirmationRequest(
    String runId,
    String confirmationCode
) { }
