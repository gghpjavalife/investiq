package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * One-shot, provider-only probe. Its bootstrap intentionally avoids component scanning and
 * auto-configuration so invoking it cannot start the pipeline, scheduler, or persistence layer.
 */
public final class UpstoxHistoryAvailabilityVerifier {
    public static final String INSTRUMENT_KEY = "NSE_EQ|IN9175A01010";
    public static final LocalDate FROM_DATE = LocalDate.parse("2025-12-03");
    public static final LocalDate TO_DATE = LocalDate.parse("2025-12-08");

    private static final Pattern BEARER_CREDENTIAL =
        Pattern.compile("(?i)bearer\\s+[^\\s,;]+");
    private static final Pattern NAMED_CREDENTIAL =
        Pattern.compile("(?i)(access[_-]?token|authorization|cookie|set-cookie)"
            + "\\s*[=:]\\s*[^\\s,;]+");

    public record Report(
        String instrumentKey,
        LocalDate fromDate,
        LocalDate toDate,
        boolean providerSucceeded,
        int normalizedCandleCount,
        List<LocalDate> returnedTradeDates,
        boolean tradingDateCoverageVerified,
        List<LocalDate> missingExpectedTradingDates,
        String providerError
    ) {
        public Report {
            returnedTradeDates = List.copyOf(returnedTradeDates);
            missingExpectedTradingDates = List.copyOf(missingExpectedTradingDates);
        }
    }

    public Report verify(
        UpstoxYahooMarketDataSource provider,
        MarketDataInstrument instrument,
        LocalDate fromDate,
        LocalDate toDate,
        List<MarketTradingCalendarSnapshot> calendars
    ) {
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new IllegalArgumentException("A valid history date range is required.");
        }
        List<MarketTradingCalendarSnapshot> calendarSnapshots =
            calendars == null ? List.of() : calendars;

        try {
            String resolvedKey = provider.resolveDailyHistoryV3InstrumentKey(instrument);
            if (!resolvedKey.equals(instrument.instrumentKey())) {
                throw new IllegalArgumentException(
                    "The selected canonical instrument key did not resolve unchanged."
                );
            }

            List<MarketDataPipelineRecord> records = provider.fetchDailyHistoryV3(
                List.of(instrument),
                fromDate,
                toDate
            );
            if (records.size() != 1
                || !instrument.instrumentKey().equals(records.get(0).instrumentKey())) {
                throw new IllegalStateException(
                    "The provider did not return exactly one record for the selected instrument."
                );
            }

            JsonNode candles = records.get(0).payload();
            if (!candles.isArray()) {
                throw new IllegalStateException("The provider returned an invalid candle payload.");
            }
            List<LocalDate> rawDates = new ArrayList<>();
            candles.forEach(candle -> rawDates.add(
                LocalDate.parse(candle.path("trade_date").asText())
            ));
            List<LocalDate> returnedDates = rawDates.stream().distinct().sorted().toList();

            CalendarComparison comparison = compareCalendar(
                instrument,
                fromDate,
                toDate,
                returnedDates,
                calendarSnapshots
            );
            return new Report(
                instrument.instrumentKey(),
                fromDate,
                toDate,
                true,
                candles.size(),
                returnedDates,
                comparison.verified(),
                comparison.missingDates(),
                null
            );
        } catch (NoHistoryAvailableException noHistory) {
            CalendarComparison comparison = compareCalendar(
                instrument,
                fromDate,
                toDate,
                List.of(),
                calendarSnapshots
            );
            return new Report(
                instrument.instrumentKey(),
                fromDate,
                toDate,
                true,
                0,
                List.of(),
                comparison.verified(),
                comparison.missingDates(),
                null
            );
        } catch (RuntimeException failure) {
            return new Report(
                instrument.instrumentKey(),
                fromDate,
                toDate,
                false,
                0,
                List.of(),
                false,
                List.of(),
                sanitize(failure.getMessage())
            );
        }
    }

    public static void main(String[] args) {
        int exitCode = 0;
        try (ConfigurableApplicationContext context =
                 new SpringApplicationBuilder(VerifierConfiguration.class)
                         .profiles("local", "upstox-history-verifier")
                     .web(WebApplicationType.NONE)
                     .run(args)) {
            UpstoxYahooMarketDataSource provider =
                context.getBean(UpstoxYahooMarketDataSource.class);
            VersionedMarketTradingCalendarSource calendarSource =
                context.getBean(VersionedMarketTradingCalendarSource.class);
            Report report = new UpstoxHistoryAvailabilityVerifier().verify(
                provider,
                probeInstrument(),
                FROM_DATE,
                TO_DATE,
                calendarSource.load()
            );
            print(report);
            if (!report.providerSucceeded()) {
                exitCode = 1;
            }
        } catch (RuntimeException failure) {
            System.err.println("Provider verification failed: " + sanitize(failure.getMessage()));
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static MarketDataInstrument probeInstrument() {
        return new MarketDataInstrument(
            INSTRUMENT_KEY,
            "HISTORY_AVAILABILITY_PROBE",
            "NSE",
            "XNSE",
            "{}",
            "{}"
        );
    }

    static String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "Provider verification failed without a diagnostic message.";
        }
        String sanitized = BEARER_CREDENTIAL.matcher(message).replaceAll("Bearer [redacted]");
        sanitized = NAMED_CREDENTIAL.matcher(sanitized).replaceAll("$1=[redacted]");
        sanitized = sanitized.replaceAll("[\\r\\n\\t]", " ").replaceAll("\\s+", " ").trim();
        return sanitized.length() <= 240 ? sanitized : sanitized.substring(0, 240);
    }

    private static CalendarComparison compareCalendar(
        MarketDataInstrument instrument,
        LocalDate fromDate,
        LocalDate toDate,
        List<LocalDate> returnedDates,
        List<MarketTradingCalendarSnapshot> calendars
    ) {
        Optional<MarketExchange> exchange =
            MarketExchange.fromInstrumentExchange(instrument.exchange());
        if (exchange.isEmpty()) {
            return CalendarComparison.unverified();
        }

        List<MarketTradingCalendarSnapshot> covering = calendars.stream()
            .filter(snapshot -> snapshot.exchange() == exchange.get())
            .filter(snapshot -> snapshot.segment() == MarketSegment.EQUITY_CASH)
            .filter(snapshot -> !snapshot.validFrom().isAfter(fromDate))
            .filter(snapshot -> !snapshot.validThrough().isBefore(toDate))
            .toList();
        if (covering.size() != 1) {
            return CalendarComparison.unverified();
        }

        MarketTradingCalendarSnapshot snapshot = covering.get(0);
        List<LocalDate> expectedDates = new ArrayList<>();
        for (LocalDate date = fromDate; !date.isAfter(toDate); date = date.plusDays(1)) {
            LocalDate sessionDate = date;
            boolean specialSession = snapshot.specialSessions().stream()
                .anyMatch(session -> session.sessionDate().equals(sessionDate));
            boolean holiday = snapshot.holidays().stream()
                .anyMatch(declaration -> declaration.sessionDate().equals(sessionDate));
            if (specialSession
                || (!holiday && snapshot.regularTradingDays().contains(date.getDayOfWeek()))) {
                expectedDates.add(date);
            }
        }
        List<LocalDate> missingDates = expectedDates.stream()
            .filter(date -> !returnedDates.contains(date))
            .toList();
        return new CalendarComparison(true, missingDates);
    }

    private static void print(Report report) {
        System.out.println("Instrument key: " + report.instrumentKey());
        System.out.println("Requested date range: " + report.fromDate() + " to " + report.toDate());
        System.out.println("Provider result: "
            + (report.providerSucceeded() ? "SUCCESS" : "FAILURE"));
        System.out.println("Normalized candle count: " + report.normalizedCandleCount());
        System.out.println("Returned trade dates: "
            + (report.returnedTradeDates().isEmpty()
                ? "none"
                : String.join(", ", report.returnedTradeDates().stream()
                    .map(LocalDate::toString)
                    .toList())));
        if (report.tradingDateCoverageVerified()) {
            System.out.println("Missing expected trading dates: "
                + (report.missingExpectedTradingDates().isEmpty()
                    ? "none"
                    : String.join(", ", report.missingExpectedTradingDates().stream()
                        .map(LocalDate::toString)
                        .toList())));
        } else {
            System.out.println("Missing expected trading dates: UNVERIFIED "
                + "(no verified calendar snapshot covers the requested range)");
        }
        if (report.providerError() != null) {
            System.out.println("Sanitized provider error: " + report.providerError());
        }
    }

    private record CalendarComparison(boolean verified, List<LocalDate> missingDates) {
        private CalendarComparison {
            missingDates = List.copyOf(missingDates);
        }

        private static CalendarComparison unverified() {
            return new CalendarComparison(false, List.of());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("upstox-history-verifier")
    static class VerifierConfiguration {
        @Bean
        ObjectMapper verifierObjectMapper() {
            return new ObjectMapper();
        }

        @Bean
        UpstoxYahooMarketDataSource verifierUpstoxSource(
            ObjectMapper mapper,
            Environment environment
        ) {
            return new UpstoxYahooMarketDataSource(
                mapper,
                environment.getProperty(
                    "investiq.market-data.upstox-base-url",
                    "https://api.upstox.com"
                ),
                environment.getProperty(
                    "investiq.market-data.yahoo-chart-base-url",
                    "https://query1.finance.yahoo.com/v8/finance/chart"
                ),
                environment.getProperty("investiq.research.turso.analytics-token", ""),
                null
            );
        }

        @Bean
        VersionedMarketTradingCalendarSource verifierCalendarSource(ObjectMapper mapper) {
            return new VersionedMarketTradingCalendarSource(
                mapper,
                new DefaultResourceLoader()
            );
        }
    }
}
