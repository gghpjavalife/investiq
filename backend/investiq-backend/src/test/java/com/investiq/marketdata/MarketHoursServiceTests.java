package com.investiq.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.marketdata.service.MarketHolidayCalendar;
import com.investiq.marketdata.service.MarketHoursService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MarketHoursServiceTests {
    @Test
    void respectsIstSessionBoundariesAndWeekends() {
        var service = new MarketHoursService(calendar(Set.of()), Clock.systemUTC());

        assertThat(service.isMarketOpen(Instant.parse("2026-11-16T03:45:00Z"))).isTrue();
        assertThat(service.isMarketOpen(Instant.parse("2026-11-16T10:00:00Z"))).isTrue();
        assertThat(service.isMarketOpen(Instant.parse("2026-11-16T10:00:01Z"))).isFalse();
        assertThat(service.isMarketOpen(Instant.parse("2026-11-15T05:00:00Z"))).isFalse();
    }

    @Test
    void calculatesLatestCompletedWeekdayAndSkipsConfiguredHolidays() {
        var service = new MarketHoursService(
            calendar(Set.of(LocalDate.parse("2026-11-16"))),
            Clock.fixed(Instant.parse("2026-11-17T06:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(service.latestCompletedTradingDate(
            Instant.parse("2026-11-16T05:00:00Z")
        )).isEqualTo(LocalDate.parse("2026-11-13"));
        assertThat(service.latestCompletedTradingDate(
            Instant.parse("2026-11-16T10:00:00Z")
        )).isEqualTo(LocalDate.parse("2026-11-13"));
        assertThat(service.status().holidayCalendar()).isEqualTo("TEST_FIXTURE");
    }

    private MarketHolidayCalendar calendar(Set<LocalDate> holidays) {
        return new MarketHolidayCalendar() {
            @Override
            public boolean isHoliday(LocalDate date) {
                return holidays.contains(date);
            }

            @Override
            public String source() {
                return "TEST_FIXTURE";
            }

            @Override
            public boolean isConfigured() {
                return true;
            }
        };
    }
}
