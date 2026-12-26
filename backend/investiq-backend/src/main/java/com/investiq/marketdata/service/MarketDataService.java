package com.investiq.marketdata.service;

import com.investiq.marketdata.model.Instrument;
import com.investiq.marketdata.model.MarketDataFreshness;
import com.investiq.marketdata.model.MarketDataMetadata;
import com.investiq.marketdata.model.MarketDataSnapshot;
import com.investiq.marketdata.model.MarketDataStatusResponse;
import com.investiq.marketdata.model.MarketQuote;
import com.investiq.marketdata.model.OhlcvBar;
import com.investiq.marketdata.model.ProviderMarketDataSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MarketDataService {
    private final MarketDataProvider provider;
    private final MarketDataNormalizer normalizer;
    private final MarketHoursService marketHours;
    private final Clock clock;
    private final long quoteTtlSeconds;

    public MarketDataService(
        MarketDataProvider provider,
        MarketDataNormalizer normalizer,
        MarketHoursService marketHours,
        Clock clock,
        @Value("${investiq.market-data.quote-ttl-seconds:180}") long quoteTtlSeconds
    ) {
        if (quoteTtlSeconds < 0) {
            throw new IllegalArgumentException("Market-data TTL must not be negative.");
        }
        this.provider = provider;
        this.normalizer = normalizer;
        this.marketHours = marketHours;
        this.clock = clock;
        this.quoteTtlSeconds = quoteTtlSeconds;
    }

    public MarketDataSnapshot<MarketQuote> quote(String instrumentKey) {
        String key = normalizer.canonicalInstrumentKey(instrumentKey);
        Optional<ProviderMarketDataSnapshot> snapshot = provider.snapshot(key);
        if (snapshot.isEmpty() || snapshot.get().quote() == null) {
            return new MarketDataSnapshot<>(null, unavailable("No quote is available for this instrument."));
        }
        ProviderMarketDataSnapshot raw = snapshot.get();
        MarketDataMetadata metadata = metadata(key, raw.fetchedAt());
        MarketQuote quote = metadata.freshness() == MarketDataFreshness.FUTURE_TIMESTAMP
            ? null
            : normalizer.normalizeQuote(key, raw.quote());
        return new MarketDataSnapshot<>(quote, metadata);
    }

    public MarketDataSnapshot<List<OhlcvBar>> dailyCandles(String instrumentKey) {
        String key = normalizer.canonicalInstrumentKey(instrumentKey);
        Optional<ProviderMarketDataSnapshot> snapshot = provider.snapshot(key);
        if (snapshot.isEmpty() || snapshot.get().dailyCandles() == null) {
            return new MarketDataSnapshot<>(
                List.of(),
                unavailable("Daily OHLCV history is unavailable.")
            );
        }
        ProviderMarketDataSnapshot raw = snapshot.get();
        MarketDataMetadata metadata = metadata(key, raw.fetchedAt());
        List<OhlcvBar> candles = metadata.freshness() == MarketDataFreshness.FUTURE_TIMESTAMP
            ? List.of()
            : normalizer.normalizeDailyCandles(raw.dailyCandles());
        if (candles.isEmpty() && metadata.freshness() == MarketDataFreshness.FRESH) {
            metadata = new MarketDataMetadata(
                metadata.provider(),
                MarketDataFreshness.UNAVAILABLE,
                metadata.fetchedAt(),
                metadata.ageSeconds(),
                metadata.ttlSeconds(),
                metadata.marketOpen(),
                metadata.timezone(),
                "No valid daily OHLCV bars were supplied."
            );
        }
        return new MarketDataSnapshot<>(candles, metadata);
    }

    public List<Instrument> searchInstruments(String query) {
        return provider.searchInstruments(query == null ? "" : query).stream()
            .map(normalizer::normalizeInstrument)
            .toList();
    }

    public MarketDataStatusResponse status() {
        List<Instrument> instruments = searchInstruments("");
        if (instruments.isEmpty()) {
            return new MarketDataStatusResponse(
                provider.providerName(),
                "MOCK",
                false,
                unavailable("No instrument fixture is registered."),
                marketHours.status()
            );
        }
        MarketDataSnapshot<MarketQuote> sample = quote(instruments.get(0).instrumentKey());
        return new MarketDataStatusResponse(
            provider.providerName(),
            "MOCK",
            sample.data() != null,
            sample.metadata(),
            marketHours.status()
        );
    }

    private MarketDataMetadata metadata(String instrumentKey, Instant fetchedAt) {
        Instant now = clock.instant();
        if (fetchedAt == null) {
            return unavailable("Provider did not supply a fetch timestamp.");
        }
        long ageSeconds = Duration.between(fetchedAt, now).getSeconds();
        MarketDataFreshness freshness = fetchedAt.isAfter(now)
            ? MarketDataFreshness.FUTURE_TIMESTAMP
            : ageSeconds < quoteTtlSeconds
                ? MarketDataFreshness.FRESH
                : MarketDataFreshness.STALE;
        String message = switch (freshness) {
            case FRESH -> "Snapshot is within the configured freshness window.";
            case STALE -> "Snapshot is older than the configured freshness window.";
            case FUTURE_TIMESTAMP -> "Future-dated snapshot was rejected.";
            case UNAVAILABLE -> "Market data is unavailable.";
        };
        return new MarketDataMetadata(
            provider.providerName(),
            freshness,
            fetchedAt,
            ageSeconds,
            quoteTtlSeconds,
            marketHours.isMarketOpen(
                marketExchange(instrumentKey),
                MarketSegment.EQUITY_CASH,
                now
            ),
            MarketHoursService.MARKET_ZONE.getId(),
            message
        );
    }

    private MarketDataMetadata unavailable(String message) {
        return new MarketDataMetadata(
            provider.providerName(),
            MarketDataFreshness.UNAVAILABLE,
            null,
            null,
            quoteTtlSeconds,
            marketHours.isMarketOpen(clock.instant()),
            MarketHoursService.MARKET_ZONE.getId(),
            message
        );
    }

    private MarketExchange marketExchange(String instrumentKey) {
        String prefix = instrumentKey.substring(0, instrumentKey.indexOf('|'));
        return MarketExchange.fromInstrumentExchange(prefix).orElse(MarketExchange.NSE);
    }
}
