package com.investiq.marketdata.service;

import com.investiq.marketdata.model.MarketHoursStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.springframework.stereotype.Service;

@Service
public class MarketHoursService {
    public static final java.time.ZoneId MARKET_ZONE = MarketTradingCalendarService.MARKET_ZONE;
    public static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    public static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);

    private final MarketTradingCalendarService tradingCalendar;
    private final Clock clock;

    public MarketHoursService(MarketTradingCalendarService tradingCalendar, Clock clock) {
        this.tradingCalendar = tradingCalendar;
        this.clock = clock;
    }

    public boolean isMarketOpen(Instant instant) {
        return isMarketOpen(MarketExchange.NSE, MarketSegment.EQUITY_CASH, instant);
    }

    public boolean isMarketOpen(
        MarketExchange exchange,
        MarketSegment segment,
        Instant instant
    ) {
        return tradingCalendar.status(exchange, segment, instant).state()
            == MarketTradingCalendarStatus.State.OPEN;
    }

    public MarketTradingCalendarStatus status(
        MarketExchange exchange,
        MarketSegment segment,
        Instant instant
    ) {
        return tradingCalendar.status(exchange, segment, instant);
    }

    public boolean isConfirmedClosed(
        MarketExchange exchange,
        MarketSegment segment,
        Instant instant
    ) {
        return tradingCalendar.isConfirmedClosed(exchange, segment, instant);
    }

    public LocalDate latestCompletedTradingDate(Instant instant) {
        LocalDate result = instant.atZone(MARKET_ZONE).toLocalDate();
        if (instant.atZone(MARKET_ZONE).toLocalTime().isBefore(MARKET_CLOSE)) {
            result = result.minusDays(1);
        }
        Instant sessionCloseProbe = result.atTime(MARKET_CLOSE.minusSeconds(1))
            .atZone(MARKET_ZONE)
            .toInstant();
        while (tradingCalendar.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            sessionCloseProbe
        ).state() == MarketTradingCalendarStatus.State.CLOSED) {
            result = result.minusDays(1);
            sessionCloseProbe = result.atTime(MARKET_CLOSE.minusSeconds(1))
                .atZone(MARKET_ZONE)
                .toInstant();
        }
        return result;
    }

    public MarketHoursStatus status() {
        Instant checkedAt = clock.instant();
        MarketTradingCalendarStatus calendarStatus = tradingCalendar.status(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            checkedAt
        );
        return new MarketHoursStatus(
            checkedAt,
            MARKET_ZONE.getId(),
            MARKET_OPEN,
            MARKET_CLOSE,
            calendarStatus.state() == MarketTradingCalendarStatus.State.OPEN,
            "OFFICIAL_EXCHANGE_HOLIDAY".equals(calendarStatus.reason()),
            tradingCalendar.isConfigured(MarketExchange.NSE, MarketSegment.EQUITY_CASH),
            calendarStatus.sourceUrl() == null
                ? "UNKNOWN"
                : calendarStatus.sourceUrl()
        );
    }
}
