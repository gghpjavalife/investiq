package com.investiq.marketdata.service;

import java.net.URI;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

public record MarketTradingCalendarSnapshot(
    MarketExchange exchange,
    MarketSegment segment,
    LocalDate validFrom,
    LocalDate validThrough,
    Set<DayOfWeek> regularTradingDays,
    List<SessionWindow> regularSessions,
    List<HolidayDeclaration> holidays,
    List<SpecialTradingSession> specialSessions,
    String sourceUrl,
    LocalDate lastVerifiedDate
) {
    public record SessionWindow(LocalTime startTime, LocalTime endTime) {
        public SessionWindow {
            if (startTime == null || endTime == null || !startTime.isBefore(endTime)) {
                throw new IllegalArgumentException("Trading session times are invalid.");
            }
        }

        public boolean contains(LocalTime time) {
            return !time.isBefore(startTime) && time.isBefore(endTime);
        }
    }

    public record HolidayDeclaration(
        LocalDate sessionDate,
        MarketExchange exchange,
        MarketSegment segment,
        String sourceUrl,
        LocalDate lastVerifiedDate
    ) { }

    public record SpecialTradingSession(
        LocalDate sessionDate,
        LocalTime startTime,
        LocalTime endTime,
        MarketExchange exchange,
        MarketSegment segment,
        String sourceUrl,
        LocalDate lastVerifiedDate
    ) {
        public SpecialTradingSession {
            if (sessionDate == null || startTime == null || endTime == null
                || !startTime.isBefore(endTime)) {
                throw new IllegalArgumentException("Special trading session is invalid.");
            }
        }

        public SessionWindow window() {
            return new SessionWindow(startTime, endTime);
        }
    }

    public MarketTradingCalendarSnapshot {
        if (exchange == null || segment == null
            || validFrom == null || validThrough == null
            || validThrough.isBefore(validFrom)
            || regularTradingDays == null || regularSessions == null
            || holidays == null || specialSessions == null
            || lastVerifiedDate == null) {
            throw new IllegalArgumentException("Verified trading calendar data is incomplete.");
        }
        validateOfficialUrl(exchange, sourceUrl);
        regularTradingDays = Set.copyOf(regularTradingDays);
        regularSessions = List.copyOf(regularSessions);
        holidays = List.copyOf(holidays);
        specialSessions = List.copyOf(specialSessions);
        if (regularTradingDays.isEmpty() || regularSessions.isEmpty()) {
            throw new IllegalArgumentException("Regular trading schedule is required.");
        }
        for (HolidayDeclaration holiday : holidays) {
            validateEvent(exchange, segment, holiday.exchange(), holiday.segment(),
                holiday.sessionDate(), validFrom, validThrough, holiday.sourceUrl(),
                holiday.lastVerifiedDate());
        }
        for (SpecialTradingSession session : specialSessions) {
            validateEvent(exchange, segment, session.exchange(), session.segment(),
                session.sessionDate(), validFrom, validThrough, session.sourceUrl(),
                session.lastVerifiedDate());
        }
    }

    static void validateOfficialUrl(MarketExchange exchange, String sourceUrl) {
        if (exchange == null || sourceUrl == null || sourceUrl.isBlank()) {
            throw new IllegalArgumentException("An official exchange calendar URL is required.");
        }
        try {
            URI uri = URI.create(sourceUrl);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                || host == null
                || !(host.equalsIgnoreCase(exchange.officialDomain())
                    || host.toLowerCase(java.util.Locale.ROOT)
                        .endsWith("." + exchange.officialDomain()))) {
                throw new IllegalArgumentException(
                    "Calendar source URL must use the official " + exchange + " domain."
                );
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                "Calendar source URL must use the official " + exchange + " domain.",
                exception
            );
        }
    }

    private static void validateEvent(
        MarketExchange expectedExchange,
        MarketSegment expectedSegment,
        MarketExchange eventExchange,
        MarketSegment eventSegment,
        LocalDate eventDate,
        LocalDate validFrom,
        LocalDate validThrough,
        String eventSourceUrl,
        LocalDate eventLastVerifiedDate
    ) {
        if (eventDate == null || eventExchange != expectedExchange
            || eventSegment != expectedSegment || eventLastVerifiedDate == null
            || eventDate.isBefore(validFrom) || eventDate.isAfter(validThrough)) {
            throw new IllegalArgumentException(
                "Calendar event must identify its date, exchange, segment, and verification date."
            );
        }
        validateOfficialUrl(expectedExchange, eventSourceUrl);
    }
}
