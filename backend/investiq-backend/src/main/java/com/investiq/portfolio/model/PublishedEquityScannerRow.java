package com.investiq.portfolio.model;

import java.util.Map;

public record PublishedEquityScannerRow(
    String ticker,
    String instrumentKey,
    String exchange,
    String sector,
    Boolean isFno,
    Double price,
    Double dailyChangePct,
    Double oneMonthChangePct,
    Double threeMonthChangePct,
    Double relativeVolume,
    Double rsi14,
    Integer positiveChecks,
    Integer signalScore,
    String recommendation,
    String horizon,
    String fundGrade,
    Double piotroskiF,
    String gateReason,
    Boolean stage2Passed,
    Boolean isLocked,
    Integer historyBars,
    String updatedAt,
    Map<String, Object> instrument,
    Map<String, Object> quote,
    Map<String, Object> features,
    Map<String, Object> fundamentals,
    Map<String, Object> decision,
    Map<String, Object> enrichment,
    Map<String, Object> macro,
    Object macroFetchedAt
) {
}
