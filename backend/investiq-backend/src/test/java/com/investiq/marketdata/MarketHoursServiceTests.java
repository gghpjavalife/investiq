package com.investiq.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketHoursService;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MarketHoursServiceTests {
    private static final String NSE_SOURCE =
        "https://www.nseindia.com/resources/exchange-communication-holidays";

    @Test
    void respectsVerifiedSessionBoundariesAndSpecialExchangeClosures() {
        var clock = Clock.fixed(Instant.parse("2026-11-17T06:00:00Z"), ZoneOffset.UTC);
        var service = new MarketTradingCalendarService(clock);
        service.refresh(List.of(snapshot(Set.of(LocalDate.parse("2026-11-16")))));
        var hours = new MarketHoursService(service, clock);

        assertThat(hours.isMarketOpen(Instant.parse("2026-11-16T03:45:00Z"))).isFalse();
        assertThat(hours.isMarketOpen(Instant.parse("2026-11-17T03:45:00Z"))).isTrue();
        assertThat(hours.isMarketOpen(Instant.parse("2026-11-17T10:00:01Z"))).isFalse();
        assertThat(hours.isMarketOpen(Instant.parse("2026-11-15T05:00:00Z"))).isFalse();
        assertThat(hours.status().holidayCalendarConfigured()).isTrue();
        assertThat(hours.status().holidayCalendar()).isEqualTo(NSE_SOURCE);
    }

    @Test
    void latestCompletedTradingDateSkipsOnlyConfirmedClosedDays() {
        var clock = Clock.fixed(Instant.parse("2026-11-17T06:00:00Z"), ZoneOffset.UTC);
        var service = new MarketTradingCalendarService(clock);
        service.refresh(List.of(snapshot(Set.of(LocalDate.parse("2026-11-16")))));
        var hours = new MarketHoursService(service, clock);

        assertThat(hours.latestCompletedTradingDate(
            Instant.parse("2026-11-16T05:00:00Z")
        )).isEqualTo(LocalDate.parse("2026-11-13"));
        assertThat(hours.latestCompletedTradingDate(
            Instant.parse("2026-11-16T10:00:00Z")
        )).isEqualTo(LocalDate.parse("2026-11-13"));
    }

    private MarketTradingCalendarSnapshot snapshot(Set<LocalDate> holidayDates) {
        List<MarketTradingCalendarSnapshot.HolidayDeclaration> holidays =
            holidayDates.stream()
                .map(date -> new MarketTradingCalendarSnapshot.HolidayDeclaration(
                    date,
                    MarketExchange.NSE,
                    MarketSegment.EQUITY_CASH,
                    NSE_SOURCE,
                    LocalDate.parse("2026-11-01")
                ))
                .toList();
        return new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            holidays,
            List.of(),
            NSE_SOURCE,
            LocalDate.parse("2026-11-01")
        );
    }
}
