package com.investiq.scheduling.model;

import java.time.LocalDate;
import java.util.List;

public record ManualHistoryBackfillRequest(
    String runId,
    LocalDate fromDate,
    LocalDate toDate,
    List<String> instrumentKeys,
    boolean confirmed
) {
}
