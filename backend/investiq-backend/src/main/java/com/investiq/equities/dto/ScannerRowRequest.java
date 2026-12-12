package com.investiq.equities.dto;

public record ScannerRowRequest(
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
