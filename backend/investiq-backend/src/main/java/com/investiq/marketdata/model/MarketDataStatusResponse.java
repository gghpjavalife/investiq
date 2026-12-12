package com.investiq.marketdata.model;

public record MarketDataStatusResponse(
    String provider,
    String mode,
    boolean available,
    MarketDataMetadata metadata,
    MarketHoursStatus marketHours
) {
}
