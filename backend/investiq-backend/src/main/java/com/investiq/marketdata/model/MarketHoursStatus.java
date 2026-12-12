package com.investiq.marketdata.model;

import java.time.Instant;
import java.time.LocalTime;

public record MarketHoursStatus(
    Instant checkedAt,
    String timezone,
    LocalTime marketOpenTime,
    LocalTime marketCloseTime,
    boolean marketOpen,
    boolean holiday,
    boolean holidayCalendarConfigured,
    String holidayCalendar
) {
}
