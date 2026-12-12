package com.investiq.marketdata.model;

import java.time.Instant;

public record MarketDataMetadata(
    String provider,
    MarketDataFreshness freshness,
    Instant fetchedAt,
    Long ageSeconds,
    long ttlSeconds,
    boolean marketOpen,
    String timezone,
    String message
) {
}
