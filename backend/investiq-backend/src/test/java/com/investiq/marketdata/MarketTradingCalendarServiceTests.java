package com.investiq.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketHoursService;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot;
import com.investiq.marketdata.service.MarketTradingCalendarStatus;
import com.investiq.marketdata.service.VersionedMarketTradingCalendarSource;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

class MarketTradingCalendarServiceTests {
    private static final String NSE_SOURCE =
        "https://www.nseindia.com/resources/exchange-communication-holidays";
    private static final String BSE_SOURCE =
        "https://www.bseindia.com/markets/MarketInfo/DispNewNoticesCirculars.aspx";

    @Test
    void loadsOfficial2026ClassPathCalendarsAndLatestCompletedDate() {
        VersionedMarketTradingCalendarSource source =
            new VersionedMarketTradingCalendarSource(
                new ObjectMapper(),
                new DefaultResourceLoader()
            );
        MarketTradingCalendarService service = service();
        service.refresh(source.load());

        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T09:30:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T09:59:59Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:00:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:05:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:10:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:20:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:29:59Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T10:30:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-25T09:30:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(service.status(
            MarketExchange.BSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-24T09:30:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(service.status(
            MarketExchange.BSE,
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-25T09:30:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(new MarketHoursService(
            service,
            Clock.fixed(Instant.parse("2026-12-26T06:30:00Z"), ZoneOffset.UTC)
        ).latestCompletedTradingDate(
            Instant.parse("2026-12-26T06:30:00Z")
        )).isEqualTo(LocalDate.parse("2026-12-24"));
    }

    @Test
    void returnsRegularOpenAndExchangeSpecificHolidayStatuses() {
        var service = service();
        service.refresh(List.of(
            snapshot(MarketExchange.NSE, MarketSegment.EQUITY_CASH, NSE_SOURCE,
                Set.of(LocalDate.parse("2026-12-25")), List.of()),
            snapshot(MarketExchange.BSE, MarketSegment.EQUITY_CASH, BSE_SOURCE,
                Set.of(), List.of())
        ));

        assertThat(status(service, MarketExchange.NSE, "2026-12-24T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(status(service, MarketExchange.NSE, "2026-12-25T05:00:00Z"))
            .satisfies(result -> {
                assertThat(result.state()).isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
                assertThat(result.reason()).isEqualTo("OFFICIAL_EXCHANGE_HOLIDAY");
                assertThat(result.sourceUrl()).isEqualTo(NSE_SOURCE);
                assertThat(result.lastVerifiedDate()).isEqualTo(LocalDate.parse("2026-12-01"));
            });
        assertThat(status(service, MarketExchange.BSE, "2026-12-25T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(status(service, MarketExchange.BSE, "2026-12-24T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.OPEN);
    }

    @Test
    void specialSaturdaySessionOverridesWeekendAndHoliday() {
        var date = LocalDate.parse("2026-12-26");
        var special = specialSession(MarketExchange.NSE, MarketSegment.EQUITY_CASH,
            date, LocalTime.of(10, 0), LocalTime.of(12, 30), NSE_SOURCE);
        var service = service();
        service.refresh(List.of(snapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            NSE_SOURCE,
            Set.of(date),
            List.of(special)
        )));

        assertThat(status(service, MarketExchange.NSE, "2026-12-26T04:30:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.OPEN);
        assertThat(status(service, MarketExchange.NSE, "2026-12-26T07:30:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(service.nextSpecialSessionRunAfter(
            Set.of(MarketExchange.NSE),
            MarketSegment.EQUITY_CASH,
            Instant.parse("2026-12-26T04:20:00Z"),
            Duration.ofMinutes(15)
        )).contains(Instant.parse("2026-12-26T04:30:00Z"));
    }

    @Test
    void normalWeekendIsClosedOnlyWithinVerifiedCoverage() {
        var service = service();
        service.refresh(List.of(snapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            NSE_SOURCE,
            Set.of(),
            List.of()
        )));

        assertThat(status(service, MarketExchange.NSE, "2026-12-26T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.CLOSED);
        assertThat(status(service, MarketExchange.NSE, "2027-01-02T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.UNKNOWN);
    }

    @Test
    void unknownCalendarsAndSegmentsDoNotInferClosure() {
        var service = service();
        service.refresh(List.of(snapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            NSE_SOURCE,
            Set.of(),
            List.of()
        )));

        assertThat(status(service, MarketExchange.BSE, "2026-12-25T05:00:00Z").state())
            .isEqualTo(MarketTradingCalendarStatus.State.UNKNOWN);
        assertThat(service.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_DERIVATIVES,
            Instant.parse("2026-12-25T05:00:00Z")
        ).state()).isEqualTo(MarketTradingCalendarStatus.State.UNKNOWN);
    }

    @Test
    void rejectsNonOfficialOrUnverifiedCalendarData() {
        assertThatThrownBy(() -> snapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            "https://example.com/nse-holidays",
            Set.of(),
            List.of()
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("official NSE domain");
    }

    private MarketTradingCalendarService service() {
        return new MarketTradingCalendarService(
            Clock.fixed(Instant.parse("2026-12-25T05:00:00Z"), ZoneOffset.UTC)
        );
    }

    private MarketTradingCalendarStatus status(
        MarketTradingCalendarService service,
        MarketExchange exchange,
        String instant
    ) {
        return service.status(
            exchange,
            MarketSegment.EQUITY_CASH,
            Instant.parse(instant)
        );
    }

    private MarketTradingCalendarSnapshot snapshot(
        MarketExchange exchange,
        MarketSegment segment,
        String sourceUrl,
        Set<LocalDate> holidayDates,
        List<MarketTradingCalendarSnapshot.SpecialTradingSession> specialSessions
    ) {
        List<MarketTradingCalendarSnapshot.HolidayDeclaration> holidays =
            holidayDates.stream()
                .map(date -> new MarketTradingCalendarSnapshot.HolidayDeclaration(
                    date,
                    exchange,
                    segment,
                    sourceUrl,
                    LocalDate.parse("2026-12-01")
                ))
                .toList();
        return new MarketTradingCalendarSnapshot(
            exchange,
            segment,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            holidays,
            specialSessions,
            sourceUrl,
            LocalDate.parse("2026-12-01")
        );
    }

    private MarketTradingCalendarSnapshot.SpecialTradingSession specialSession(
        MarketExchange exchange,
        MarketSegment segment,
        LocalDate date,
        LocalTime start,
        LocalTime end,
        String sourceUrl
    ) {
        return new MarketTradingCalendarSnapshot.SpecialTradingSession(
            date,
            start,
            end,
            exchange,
            segment,
            sourceUrl,
            LocalDate.parse("2026-12-01")
        );
    }
}
