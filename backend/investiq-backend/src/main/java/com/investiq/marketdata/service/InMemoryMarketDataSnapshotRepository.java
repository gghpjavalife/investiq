package com.investiq.marketdata.service;

import com.investiq.marketdata.model.ProviderMarketDataSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class InMemoryMarketDataSnapshotRepository implements MarketDataSnapshotRepository {
    public static final String FIXTURE_KEY = "NSE_EQ|TEST000001";

    private final ProviderMarketDataSnapshot fixture;
    private final List<Map<String, Object>> instruments;

    public InMemoryMarketDataSnapshotRepository(Clock clock) {
        Instant fetchedAt = clock.instant();
        fixture = new ProviderMarketDataSnapshot(
            FIXTURE_KEY,
            Map.of(
                "symbol", "TEST",
                "last_price", "101.5",
                "ohlc", Map.of(
                    "open", "99.0",
                    "high", "105.0",
                    "low", "95.0",
                    "close", "100.0"
                ),
                "volume", "15000",
                "average_price", "100.25",
                "oi", "0",
                "depth", Map.of(
                    "buy", List.of(Map.of("price", "101.0", "quantity", "12", "orders", "2")),
                    "sell", List.of(Map.of("price", "102.0", "quantity", "9", "orders", "1"))
                ),
                "lower_circuit_limit", "90.0",
                "upper_circuit_limit", "120.0",
                "timestamp", fetchedAt.toString()
            ),
            List.of(
                List.of("2026-12-11T00:00:00+05:30", "99", "105", "95", "101.5", "15000"),
                List.of("2026-12-10T00:00:00+05:30", "98", "103", "94", "100", "12000")
            ),
            Map.of(
                "instrument_key", FIXTURE_KEY,
                "symbol", "TEST",
                "segment", "NSE_EQ",
                "name", "Synthetic market-data fixture",
                "currency", "INR",
                "is_active", true
            ),
            fetchedAt
        );
        instruments = List.of(fixture.instrument());
    }

    @Override
    public Optional<ProviderMarketDataSnapshot> findByInstrumentKey(
        String canonicalInstrumentKey
    ) {
        return FIXTURE_KEY.equals(canonicalInstrumentKey)
            ? Optional.of(fixture)
            : Optional.empty();
    }

    @Override
    public List<Map<String, Object>> searchInstruments(String query) {
        String normalized = query == null ? "" : query.trim().toUpperCase();
        return instruments.stream()
            .filter(instrument -> normalized.isEmpty()
                || instrument.get("symbol").toString().toUpperCase().contains(normalized)
                || instrument.get("instrument_key").toString().toUpperCase().contains(normalized))
            .toList();
    }
}
