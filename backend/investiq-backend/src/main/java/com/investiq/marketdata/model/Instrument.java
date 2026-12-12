package com.investiq.marketdata.model;

public record Instrument(
    String instrumentKey,
    String symbol,
    String exchange,
    String name,
    String currency,
    boolean active
) {
}
