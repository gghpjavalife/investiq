package com.investiq.marketdata.service;

import java.time.Instant;
import java.time.LocalDate;

public record MarketTradingCalendarStatus(
    State state,
    String reason,
    MarketExchange exchange,
    MarketSegment segment,
    LocalDate sessionDate,
    Instant checkedAt,
    String sourceUrl,
    LocalDate lastVerifiedDate
) {
    public enum State {
        OPEN,
        CLOSED,
        UNKNOWN
    }
}
