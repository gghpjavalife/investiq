package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

@Component
public class VersionedMarketTradingCalendarSource {
    private static final List<String> RESOURCE_PATHS = List.of(
        "classpath:market-calendars/nse.json",
        "classpath:market-calendars/bse.json"
    );

    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;

    public VersionedMarketTradingCalendarSource(
        ObjectMapper objectMapper,
        ResourceLoader resourceLoader
    ) {
        this.objectMapper = objectMapper;
        this.resourceLoader = resourceLoader;
    }

    public List<MarketTradingCalendarSnapshot> load() {
        List<MarketTradingCalendarSnapshot> snapshots = new ArrayList<>();
        for (String path : RESOURCE_PATHS) {
            Resource resource = resourceLoader.getResource(path);
            try (InputStream input = resource.getInputStream()) {
                JsonNode root = objectMapper.readTree(input);
                MarketExchange exchange = MarketExchange.valueOf(
                    requiredText(root, "exchange")
                );
                String rootSourceUrl = requiredText(root, "sourceUrl");
                for (JsonNode calendar : root.path("calendars")) {
                    MarketTradingCalendarSnapshot snapshot = parseCalendar(
                        exchange, rootSourceUrl, calendar
                    );
                    snapshots.add(snapshot);
                }
            } catch (IOException | RuntimeException exception) {
                throw new IllegalStateException(
                    "Unable to load versioned market calendar resource " + path + ".",
                    exception
                );
            }
        }
        return List.copyOf(snapshots);
    }

    private MarketTradingCalendarSnapshot parseCalendar(
        MarketExchange exchange,
        String rootSourceUrl,
        JsonNode node
    ) {
        MarketSegment segment = MarketSegment.valueOf(requiredText(node, "segment"));
        String sourceUrl = node.path("sourceUrl").asText(rootSourceUrl);
        LocalDate lastVerifiedDate = LocalDate.parse(requiredText(node, "lastVerifiedDate"));
        EnumSet<DayOfWeek> regularDays = EnumSet.noneOf(DayOfWeek.class);
        node.path("regularTradingDays").forEach(day ->
            regularDays.add(DayOfWeek.valueOf(day.asText()))
        );
        List<MarketTradingCalendarSnapshot.SessionWindow> regularSessions =
            new ArrayList<>();
        node.path("regularSessions").forEach(session -> regularSessions.add(
            new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.parse(requiredText(session, "startTime")),
                LocalTime.parse(requiredText(session, "endTime"))
            )
        ));
        List<MarketTradingCalendarSnapshot.HolidayDeclaration> holidays =
            new ArrayList<>();
        node.path("holidays").forEach(holiday -> holidays.add(
            new MarketTradingCalendarSnapshot.HolidayDeclaration(
                LocalDate.parse(requiredText(holiday, "sessionDate")),
                MarketExchange.valueOf(requiredText(holiday, "exchange")),
                MarketSegment.valueOf(requiredText(holiday, "segment")),
                requiredText(holiday, "sourceUrl"),
                LocalDate.parse(requiredText(holiday, "lastVerifiedDate"))
            )
        ));
        List<MarketTradingCalendarSnapshot.SpecialTradingSession> specialSessions =
            new ArrayList<>();
        node.path("specialSessions").forEach(session -> specialSessions.add(
            new MarketTradingCalendarSnapshot.SpecialTradingSession(
                LocalDate.parse(requiredText(session, "sessionDate")),
                LocalTime.parse(requiredText(session, "startTime")),
                LocalTime.parse(requiredText(session, "endTime")),
                MarketExchange.valueOf(requiredText(session, "exchange")),
                MarketSegment.valueOf(requiredText(session, "segment")),
                requiredText(session, "sourceUrl"),
                LocalDate.parse(requiredText(session, "lastVerifiedDate"))
            )
        ));
        return new MarketTradingCalendarSnapshot(
            exchange,
            segment,
            LocalDate.parse(requiredText(node, "validFrom")),
            LocalDate.parse(requiredText(node, "validThrough")),
            regularDays,
            regularSessions,
            holidays,
            specialSessions,
            sourceUrl,
            lastVerifiedDate
        );
    }

    private String requiredText(JsonNode node, String field) {
        String value = node.path(field).asText();
        if (value.isBlank() || "null".equals(value)) {
            throw new IllegalArgumentException("Calendar field " + field + " is required.");
        }
        return value;
    }
}
