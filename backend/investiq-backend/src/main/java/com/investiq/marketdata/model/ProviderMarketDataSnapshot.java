package com.investiq.marketdata.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record ProviderMarketDataSnapshot(
    String instrumentKey,
    Map<String, Object> quote,
    List<?> dailyCandles,
    Map<String, Object> instrument,
    Instant fetchedAt
) {
}
