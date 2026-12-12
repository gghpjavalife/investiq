package com.investiq.equities.model;

public record ScannerResult(
    String ticker,
    String instrumentKey,
    String recommendation,
    Double price,
    Double rsi14,
    Integer positiveSignals,
    Integer signalScore,
    boolean passesFilters
) {
}
