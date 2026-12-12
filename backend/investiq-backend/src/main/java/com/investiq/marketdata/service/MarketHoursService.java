package com.investiq.marketdata.service;

import com.investiq.marketdata.model.MarketHoursStatus;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Service;

@Service
public class MarketHoursService {
    public static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    public static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    public static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);

    private final MarketHolidayCalendar holidayCalendar;
    private final Clock clock;

    public MarketHoursService(MarketHolidayCalendar holidayCalendar, Clock clock) {
        this.holidayCalendar = holidayCalendar;
        this.clock = clock;
    }

    public boolean isMarketOpen(Instant instant) {
        ZonedDateTime local = instant.atZone(MARKET_ZONE);
        LocalTime time = local.toLocalTime();
        return isTradingWeekday(local.toLocalDate())
            && !holidayCalendar.isHoliday(local.toLocalDate())
            && !time.isBefore(MARKET_OPEN)
            && !time.isAfter(MARKET_CLOSE);
    }

    public LocalDate latestCompletedTradingDate(Instant instant) {
        ZonedDateTime local = instant.atZone(MARKET_ZONE);
        LocalDate result = local.toLocalDate();
        if (local.toLocalTime().isBefore(MARKET_CLOSE)) {
            result = result.minusDays(1);
        }
        while (!isTradingWeekday(result) || holidayCalendar.isHoliday(result)) {
            result = result.minusDays(1);
        }
        return result;
    }

    public MarketHoursStatus status() {
        Instant checkedAt = clock.instant();
        LocalDate date = checkedAt.atZone(MARKET_ZONE).toLocalDate();
        return new MarketHoursStatus(
            checkedAt,
            MARKET_ZONE.getId(),
            MARKET_OPEN,
            MARKET_CLOSE,
            isMarketOpen(checkedAt),
            holidayCalendar.isHoliday(date),
            holidayCalendar.isConfigured(),
            holidayCalendar.source()
        );
    }

    private boolean isTradingWeekday(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY;
    }
}
