package com.investiq.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.marketdata.model.MarketDataFreshness;
import com.investiq.marketdata.model.ProviderMarketDataSnapshot;
import com.investiq.marketdata.service.MarketDataNormalizer;
import com.investiq.marketdata.service.MarketDataProvider;
import com.investiq.marketdata.service.MarketDataService;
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
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MarketDataServiceTests {
    private static final Instant NOW = Instant.parse("2026-11-16T04:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void followsPythonFreshnessBoundaryAndKeepsStaleSnapshotVisible() {
        var service = service(NOW.minusSeconds(180));

        var snapshot = service.quote("NSE_EQ|TEST");

        assertThat(snapshot.metadata().freshness()).isEqualTo(MarketDataFreshness.STALE);
        assertThat(snapshot.data()).isNotNull();
        assertThat(snapshot.metadata().ageSeconds()).isEqualTo(180);
    }

    @Test
    void rejectsFutureDatedSnapshotsAndReportsUnknownInstrumentsUnavailable() {
        var futureService = service(NOW.plusSeconds(1));
        var future = futureService.quote("NSE_EQ|TEST");
        var missing = futureService.quote("NSE_EQ|MISSING");

        assertThat(future.metadata().freshness()).isEqualTo(MarketDataFreshness.FUTURE_TIMESTAMP);
        assertThat(future.data()).isNull();
        assertThat(missing.metadata().freshness()).isEqualTo(MarketDataFreshness.UNAVAILABLE);
        assertThat(missing.data()).isNull();
    }

    private MarketDataService service(Instant fetchedAt) {
        ProviderMarketDataSnapshot snapshot = new ProviderMarketDataSnapshot(
            "NSE_EQ|TEST",
            Map.of(
                "symbol", "TEST",
                "last_price", "10",
                "volume", "5",
                "timestamp", "2026-11-16T09:30:00+05:30"
            ),
            List.of(),
            Map.of(
                "instrument_key", "NSE_EQ|TEST",
                "symbol", "TEST",
                "segment", "NSE_EQ"
            ),
            fetchedAt
        );
        MarketDataProvider provider = new MarketDataProvider() {
            @Override
            public String providerName() {
                return "test-fixture";
            }

            @Override
            public Optional<ProviderMarketDataSnapshot> snapshot(String key) {
                return key.equals(snapshot.instrumentKey())
                    ? Optional.of(snapshot)
                    : Optional.empty();
            }

            @Override
            public List<Map<String, Object>> searchInstruments(String query) {
                return List.of(snapshot.instrument());
            }
        };
        var calendar = new MarketTradingCalendarService(clock);
        String sourceUrl = "https://www.nseindia.com/resources/exchange-communication-holidays";
        calendar.refresh(List.of(new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(),
            List.of(),
            sourceUrl,
            LocalDate.parse("2026-11-01")
        )));
        return new MarketDataService(
            provider,
            new MarketDataNormalizer(),
            new MarketHoursService(calendar, clock),
            clock,
            180
        );
    }
}
