package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class UpstoxHistoryAvailabilityVerifierTests {
    private static final String KEY = UpstoxHistoryAvailabilityVerifier.INSTRUMENT_KEY;
    private static final String NSE_SOURCE =
        "https://www.nseindia.com/resources/exchange-communication-holidays";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UpstoxHistoryAvailabilityVerifier verifier =
        new UpstoxHistoryAvailabilityVerifier();
    private final MarketDataInstrument instrument =
        UpstoxHistoryAvailabilityVerifier.probeInstrument();

    @Test
    void reportsNormalizedDatesAndMissingDatesUsingVerifiedCalendar() throws Exception {
        UpstoxYahooMarketDataSource provider = mock(UpstoxYahooMarketDataSource.class);
        when(provider.resolveDailyHistoryV3InstrumentKey(instrument)).thenReturn(KEY);
        when(provider.fetchDailyHistoryV3(anyList(), eq(
            UpstoxHistoryAvailabilityVerifier.FROM_DATE
        ), eq(UpstoxHistoryAvailabilityVerifier.TO_DATE))).thenReturn(List.of(
            record(objectMapper.readTree("""
                [
                  {"trade_date":"2025-12-03"},
                  {"trade_date":"2025-12-08"}
                ]
                """))
        ));

        var report = verifier.verify(
            provider,
            instrument,
            UpstoxHistoryAvailabilityVerifier.FROM_DATE,
            UpstoxHistoryAvailabilityVerifier.TO_DATE,
            List.of(verifiedNseCalendar())
        );

        assertThat(report.providerSucceeded()).isTrue();
        assertThat(report.normalizedCandleCount()).isEqualTo(2);
        assertThat(report.returnedTradeDates()).containsExactly(
            LocalDate.parse("2025-12-03"),
            LocalDate.parse("2025-12-08")
        );
        assertThat(report.tradingDateCoverageVerified()).isTrue();
        assertThat(report.missingExpectedTradingDates()).containsExactly(
            LocalDate.parse("2025-12-04"),
            LocalDate.parse("2025-12-05")
        );
        verify(provider).fetchDailyHistoryV3(
            argThat(instruments -> instruments.size() == 1
                && KEY.equals(instruments.get(0).instrumentKey())),
            eq(UpstoxHistoryAvailabilityVerifier.FROM_DATE),
            eq(UpstoxHistoryAvailabilityVerifier.TO_DATE)
        );
    }

    @Test
    void leavesTradingDateCoverageUnverifiedWithoutCoveringCalendar() throws Exception {
        UpstoxYahooMarketDataSource provider = mock(UpstoxYahooMarketDataSource.class);
        when(provider.resolveDailyHistoryV3InstrumentKey(instrument)).thenReturn(KEY);
        when(provider.fetchDailyHistoryV3(anyList(), eq(
            UpstoxHistoryAvailabilityVerifier.FROM_DATE
        ), eq(UpstoxHistoryAvailabilityVerifier.TO_DATE))).thenReturn(List.of(
            record(objectMapper.readTree("[{\"trade_date\":\"2025-12-03\"}]"))
        ));

        var report = verifier.verify(
            provider,
            instrument,
            UpstoxHistoryAvailabilityVerifier.FROM_DATE,
            UpstoxHistoryAvailabilityVerifier.TO_DATE,
            List.of()
        );

        assertThat(report.providerSucceeded()).isTrue();
        assertThat(report.tradingDateCoverageVerified()).isFalse();
        assertThat(report.missingExpectedTradingDates()).isEmpty();
    }

    @Test
    void treatsSuccessfulEmptyProviderResponseAsSuccessWithNoCandles() throws Exception {
        UpstoxYahooMarketDataSource provider = mock(UpstoxYahooMarketDataSource.class);
        when(provider.resolveDailyHistoryV3InstrumentKey(instrument)).thenReturn(KEY);
        when(provider.fetchDailyHistoryV3(anyList(), eq(
            UpstoxHistoryAvailabilityVerifier.FROM_DATE
        ), eq(UpstoxHistoryAvailabilityVerifier.TO_DATE))).thenThrow(
            new NoHistoryAvailableException(KEY, List.of())
        );

        var report = verifier.verify(
            provider,
            instrument,
            UpstoxHistoryAvailabilityVerifier.FROM_DATE,
            UpstoxHistoryAvailabilityVerifier.TO_DATE,
            List.of()
        );

        assertThat(report.providerSucceeded()).isTrue();
        assertThat(report.normalizedCandleCount()).isZero();
        assertThat(report.providerError()).isNull();
    }

    @Test
    void sanitizesProviderFailuresBeforeIncludingThemInReport() {
        UpstoxYahooMarketDataSource provider = mock(UpstoxYahooMarketDataSource.class);
        when(provider.resolveDailyHistoryV3InstrumentKey(instrument)).thenReturn(KEY);
        when(provider.fetchDailyHistoryV3(anyList(), eq(
            UpstoxHistoryAvailabilityVerifier.FROM_DATE
        ), eq(UpstoxHistoryAvailabilityVerifier.TO_DATE))).thenThrow(
            new IllegalStateException("HTTP 401; Authorization: Bearer fixture-secret")
        );

        var report = verifier.verify(
            provider,
            instrument,
            UpstoxHistoryAvailabilityVerifier.FROM_DATE,
            UpstoxHistoryAvailabilityVerifier.TO_DATE,
            List.of()
        );

        assertThat(report.providerSucceeded()).isFalse();
        assertThat(report.providerError()).contains("redacted")
            .doesNotContain("fixture-secret");
    }

    private MarketDataPipelineRecord record(com.fasterxml.jackson.databind.JsonNode candles) {
        return new MarketDataPipelineRecord(
            KEY,
            KEY,
            instrument.ticker(),
            instrument.exchange(),
            instrument.mic(),
            candles,
            java.time.Instant.parse("2025-12-09T00:00:00Z"),
            null,
            "UPSTOX_V3"
        );
    }

    private MarketTradingCalendarSnapshot verifiedNseCalendar() {
        return new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2025-12-01"),
            LocalDate.parse("2025-12-31"),
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(),
            List.of(),
            NSE_SOURCE,
            LocalDate.parse("2025-12-01")
        );
    }
}
