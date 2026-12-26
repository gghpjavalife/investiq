package com.investiq.marketdata.service;

import com.investiq.marketdata.service.MarketTradingCalendarSnapshot.HolidayDeclaration;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot.SessionWindow;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot.SpecialTradingSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class MarketTradingCalendarService {
    public static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Kolkata");
    public static final Duration RESOURCE_REFRESH_INTERVAL = Duration.ofHours(6);
    private static final Logger LOGGER =
        LoggerFactory.getLogger(MarketTradingCalendarService.class);

    private record CalendarKey(MarketExchange exchange, MarketSegment segment) { }

    private final Clock clock;
    private final VersionedMarketTradingCalendarSource source;
    private final AtomicReference<Map<CalendarKey, MarketTradingCalendarSnapshot>> cache =
        new AtomicReference<>(Map.of());
    private volatile Instant lastRefreshAt = Instant.MIN;

    @Autowired
    public MarketTradingCalendarService(
        Clock clock,
        VersionedMarketTradingCalendarSource source
    ) {
        this.clock = clock;
        this.source = source;
        refresh();
    }

    public MarketTradingCalendarService(Clock clock) {
        this.clock = clock;
        this.source = null;
    }

    public synchronized void refresh() {
        if (source == null) {
            throw new IllegalStateException(
                "No versioned market calendar source is configured."
            );
        }
        refresh(source.load());
    }

    public synchronized void refresh(
        Collection<MarketTradingCalendarSnapshot> verifiedSnapshots
    ) {
        if (verifiedSnapshots == null) {
            throw new IllegalArgumentException("Verified calendar snapshots are required.");
        }
        Map<CalendarKey, MarketTradingCalendarSnapshot> refreshed = new LinkedHashMap<>();
        for (MarketTradingCalendarSnapshot snapshot : verifiedSnapshots) {
            CalendarKey key = new CalendarKey(snapshot.exchange(), snapshot.segment());
            if (refreshed.putIfAbsent(key, snapshot) != null) {
                throw new IllegalArgumentException(
                    "Duplicate market calendar for " + snapshot.exchange()
                        + " " + snapshot.segment() + "."
                );
            }
        }
        cache.set(Map.copyOf(refreshed));
        lastRefreshAt = clock.instant();
        if (refreshed.isEmpty()) {
            LOGGER.warn(
                "No verified NSE/BSE trading calendars are loaded; market status is UNKNOWN."
            );
        }
    }

    public MarketTradingCalendarStatus status(
        MarketExchange exchange,
        MarketSegment segment,
        Instant instant
    ) {
        if (exchange == null || segment == null || instant == null) {
            throw new IllegalArgumentException(
                "Exchange, market segment, and instant are required."
            );
        }
        refreshIfDue();
        ZonedDateTime local = instant.atZone(MARKET_ZONE);
        LocalDate date = local.toLocalDate();
        MarketTradingCalendarSnapshot snapshot = cache.get()
            .get(new CalendarKey(exchange, segment));
        if (snapshot == null || date.isBefore(snapshot.validFrom())
            || date.isAfter(snapshot.validThrough())) {
            return status(
                MarketTradingCalendarStatus.State.UNKNOWN,
                "NO_VERIFIED_CALENDAR_COVERAGE",
                exchange,
                segment,
                date,
                instant,
                snapshot
            );
        }

        List<SpecialTradingSession> special = snapshot.specialSessions().stream()
            .filter(session -> session.sessionDate().equals(date))
            .toList();
        if (!special.isEmpty()) {
            boolean open = special.stream()
                .map(SpecialTradingSession::window)
                .anyMatch(window -> window.contains(local.toLocalTime()));
            SpecialTradingSession verified = special.get(0);
            return new MarketTradingCalendarStatus(
                open ? MarketTradingCalendarStatus.State.OPEN
                    : MarketTradingCalendarStatus.State.CLOSED,
                open ? "OFFICIAL_SPECIAL_SESSION"
                    : "OUTSIDE_OFFICIAL_SPECIAL_SESSION",
                exchange,
                segment,
                date,
                instant,
                verified.sourceUrl(),
                verified.lastVerifiedDate()
            );
        }

        Optional<HolidayDeclaration> holiday = snapshot.holidays().stream()
            .filter(declaration -> declaration.sessionDate().equals(date))
            .findFirst();
        if (holiday.isPresent()) {
            HolidayDeclaration declaration = holiday.get();
            return new MarketTradingCalendarStatus(
                MarketTradingCalendarStatus.State.CLOSED,
                "OFFICIAL_EXCHANGE_HOLIDAY",
                exchange,
                segment,
                date,
                instant,
                declaration.sourceUrl(),
                declaration.lastVerifiedDate()
            );
        }

        if (!snapshot.regularTradingDays().contains(local.getDayOfWeek())) {
            return status(
                MarketTradingCalendarStatus.State.CLOSED,
                "NO_REGULAR_TRADING_SESSION",
                exchange,
                segment,
                date,
                instant,
                snapshot
            );
        }
        boolean open = snapshot.regularSessions().stream()
            .anyMatch(session -> session.contains(local.toLocalTime()));
        return status(
            open ? MarketTradingCalendarStatus.State.OPEN
                : MarketTradingCalendarStatus.State.CLOSED,
            open ? "OFFICIAL_REGULAR_SESSION" : "OUTSIDE_REGULAR_SESSION",
            exchange,
            segment,
            date,
            instant,
            snapshot
        );
    }

    public boolean isConfirmedClosed(
        MarketExchange exchange,
        MarketSegment segment,
        Instant instant
    ) {
        return status(exchange, segment, instant).state()
            == MarketTradingCalendarStatus.State.CLOSED;
    }

    public boolean isConfigured(MarketExchange exchange, MarketSegment segment) {
        return cache.get().containsKey(new CalendarKey(exchange, segment));
    }

    public boolean hasAnyConfirmedOpenSession(
        Collection<MarketExchange> exchanges,
        MarketSegment segment,
        Instant instant
    ) {
        return exchanges.stream()
            .map(exchange -> status(exchange, segment, instant).state())
            .anyMatch(state -> state == MarketTradingCalendarStatus.State.OPEN);
    }

    public Optional<Instant> nextSpecialSessionRunAfter(
        Set<MarketExchange> exchanges,
        MarketSegment segment,
        Instant after,
        Duration interval
    ) {
        if (exchanges == null || exchanges.isEmpty() || segment == null || after == null
            || interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("Special-session trigger parameters are invalid.");
        }
        refreshIfDue();
        return cache.get().values().stream()
            .filter(snapshot -> snapshot.segment() == segment
                && exchanges.contains(snapshot.exchange()))
            .flatMap(snapshot -> snapshot.specialSessions().stream())
            .map(session -> nextRun(session, after, interval))
            .flatMap(Optional::stream)
            .min(Instant::compareTo);
    }

    private Optional<Instant> nextRun(
        MarketTradingCalendarSnapshot.SpecialTradingSession session,
        Instant after,
        Duration interval
    ) {
        Instant start = session.sessionDate().atTime(session.startTime())
            .atZone(MARKET_ZONE)
            .toInstant();
        Instant end = session.sessionDate().atTime(session.endTime())
            .atZone(MARKET_ZONE)
            .toInstant();
        long intervalMillis = interval.toMillis();
        long slots = after.isBefore(start)
            ? 0
            : Duration.between(start, after).toMillis() / intervalMillis + 1;
        Instant candidate = start.plusMillis(slots * intervalMillis);
        if (!candidate.isBefore(end)) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    private synchronized void refreshIfDue() {
        if (source != null
            && Duration.between(lastRefreshAt, clock.instant())
                .compareTo(RESOURCE_REFRESH_INTERVAL) >= 0) {
            refresh();
        }
    }

    private MarketTradingCalendarStatus status(
        MarketTradingCalendarStatus.State state,
        String reason,
        MarketExchange exchange,
        MarketSegment segment,
        LocalDate date,
        Instant instant,
        MarketTradingCalendarSnapshot snapshot
    ) {
        return new MarketTradingCalendarStatus(
            state,
            reason,
            exchange,
            segment,
            date,
            instant,
            snapshot == null ? null : snapshot.sourceUrl(),
            snapshot == null ? null : snapshot.lastVerifiedDate()
        );
    }
}
