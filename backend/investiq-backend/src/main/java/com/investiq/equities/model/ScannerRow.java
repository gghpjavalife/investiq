package com.investiq.equities.model;

public record ScannerRow(
    String ticker,
    String instrumentKey,
    String recommendation,
    Double price,
    Double rsi14,
    Double averageVolume20,
    Double relativeVolume,
    Double atrPct,
    Double sma50,
    Integer positiveSignals,
    Integer signalScore,
    Boolean passesFilters
) {
}
