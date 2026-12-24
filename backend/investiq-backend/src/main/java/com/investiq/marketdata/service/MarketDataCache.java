package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class MarketDataCache {
    public enum Kind {
        INSTRUMENTS,
        EQUITY_PRICES,
        EQUITY_HISTORY,
        FUNDAMENTALS,
        ENRICHMENT,
        TECHNICAL_INDICATORS,
        EQUITY_SUMMARIES,
        EQUITY_DETAILS,
        MARKET_CONTEXT,
        PUBLICATION_INPUTS
    }

    private JsonNode getStale(Key key) {
        synchronized (entries) {
            Entry cached = entries.get(key);
            return cached == null ? null : cached.value().deepCopy();
        }
    }

    public record Key(
        Kind kind,
        String market,
        String source,
        String instrumentKey,
        String version,
        String scope
    ) {
        public Key {
            Objects.requireNonNull(kind, "A cache kind is required.");
            if (blank(market) || blank(source) || blank(instrumentKey)
                || blank(version) || blank(scope)) {
                throw new IllegalArgumentException("Market-data cache keys must be complete.");
            }
        }

        private static boolean blank(String value) {
            return value == null || value.isBlank();
        }
    }

    public record Stats(long hits, long misses, long loads, long deduplicatedLoads,
                        long evictions, int entries, long bytes) { }

    public record LoadResult(JsonNode value, String status) { }

    private record Entry(JsonNode value, Instant expiresAt, long bytes) { }

    private final Clock clock;
    private final int maxEntries;
    private final long maxBytes;
    private final Map<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final ConcurrentMap<Key, CompletableFuture<JsonNode>> inFlight =
        new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> invalidationGenerations =
        new ConcurrentHashMap<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final LongAdder loads = new LongAdder();
    private final LongAdder deduplicatedLoads = new LongAdder();
    private final LongAdder evictions = new LongAdder();
    private long bytes;

    @Autowired
    public MarketDataCache(
        Clock clock,
        @Value("${investiq.market-data.cache.max-entries:4096}") int maxEntries,
        @Value("${investiq.market-data.cache.max-bytes:33554432}") long maxBytes
    ) {
        if (maxEntries < 1 || maxBytes < 1) {
            throw new IllegalArgumentException("Market-data cache bounds must be positive.");
        }
        this.clock = clock;
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
    }

    public JsonNode get(Key key) {
        synchronized (entries) {
            Entry cached = entries.get(key);
            if (cached == null) {
                misses.increment();
                return null;
            }
            if (!clock.instant().isBefore(cached.expiresAt())) {
                misses.increment();
                return null;
            }
            hits.increment();
            return cached.value().deepCopy();
        }
    }

    public JsonNode getOrLoad(Key key, Duration ttl, Supplier<JsonNode> loader) {
        return getOrLoadWithStatus(key, ttl, loader).value();
    }

    public LoadResult getOrLoadWithStatus(
        Key key,
        Duration ttl,
        Supplier<JsonNode> loader
    ) {
        return getOrLoadWithStatus(key, ttl, loader, false);
    }

    public LoadResult getOrLoadWithStatus(
        Key key,
        Duration ttl,
        Supplier<JsonNode> loader,
        boolean retainLastValidOnFailure
    ) {
        validateLoad(key, ttl, loader);
        JsonNode cached = get(key);
        if (cached != null) {
            return new LoadResult(cached, "HIT");
        }
        JsonNode lastValid = retainLastValidOnFailure ? getStale(key) : null;
        CompletableFuture<JsonNode> pending = new CompletableFuture<>();
        CompletableFuture<JsonNode> existing = inFlight.putIfAbsent(key, pending);
        if (existing != null) {
            deduplicatedLoads.increment();
            return new LoadResult(await(existing), "DEDUPLICATED");
        }
        long generation = generation(key);
        try {
            JsonNode cachedAfterElection = peek(key);
            if (cachedAfterElection != null) {
                hits.increment();
                pending.complete(cachedAfterElection.deepCopy());
                return new LoadResult(cachedAfterElection, "HIT");
            }
            JsonNode loaded = Objects.requireNonNull(
                loader.get(),
                "A market-data cache loader returned null."
            );
            loads.increment();
            if (generation(key) != generation) {
                throw new IllegalStateException(
                    "Market data changed while the cache entry was loading."
                );
            }
            putIfGenerationMatches(key, loaded, ttl, generation);
            pending.complete(loaded.deepCopy());
            return new LoadResult(loaded, "MISS");
        } catch (RuntimeException | Error failure) {
            if (lastValid != null
                && failure instanceof RuntimeException
                && !(failure instanceof com.investiq.equities.exception.EquityReadPathException)) {
                pending.complete(lastValid.deepCopy());
                return new LoadResult(lastValid, "STALE");
            }
            pending.completeExceptionally(failure);
            throw failure;
        } finally {
            inFlight.remove(key, pending);
        }
    }

    public void put(Key key, JsonNode value, Duration ttl) {
        Objects.requireNonNull(value, "A market-data cache value is required.");
        validateLoad(key, ttl, () -> value);
        synchronized (entries) {
            putLocked(key, value, ttl);
        }
    }

    public void invalidate(Kind kind, String source) {
        Objects.requireNonNull(kind, "A cache kind is required.");
        String partition = partition(kind, source);
        invalidationGenerations.merge(partition, 1L, Long::sum);
        synchronized (entries) {
            Iterator<Map.Entry<Key, Entry>> iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Key, Entry> cached = iterator.next();
                if (cached.getKey().kind() == kind
                    && (source == null || source.equals(cached.getKey().source()))) {
                    bytes -= cached.getValue().bytes();
                    iterator.remove();
                }
            }
        }
    }

    public void invalidateInstrument(
        Kind kind,
        String market,
        String source,
        String instrumentKey
    ) {
        Objects.requireNonNull(kind, "A cache kind is required.");
        invalidationGenerations.merge(
            instrumentPartition(kind, market, source, instrumentKey),
            1L,
            Long::sum
        );
        synchronized (entries) {
            Iterator<Map.Entry<Key, Entry>> iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Key, Entry> cached = iterator.next();
                Key key = cached.getKey();
                if (key.kind() == kind
                    && Objects.equals(key.market(), market)
                    && (source == null || source.equals(key.source()))
                    && Objects.equals(key.instrumentKey(), instrumentKey)) {
                    bytes -= cached.getValue().bytes();
                    iterator.remove();
                }
            }
        }
    }

    public Stats stats() {
        synchronized (entries) {
            return new Stats(
                hits.sum(), misses.sum(), loads.sum(), deduplicatedLoads.sum(),
                evictions.sum(), entries.size(), bytes
            );
        }
    }

    private void putIfGenerationMatches(
        Key key,
        JsonNode value,
        Duration ttl,
        long generation
    ) {
        synchronized (entries) {
            if (generation(key) == generation) {
                putLocked(key, value, ttl);
            }
        }
    }

    private void putLocked(Key key, JsonNode value, Duration ttl) {
        JsonNode snapshot = value.deepCopy();
        long entryBytes = snapshot.toString().getBytes(StandardCharsets.UTF_8).length;
        if (entryBytes > maxBytes) {
            return;
        }
        Entry previous = entries.remove(key);
        if (previous != null) {
            bytes -= previous.bytes();
        }
        while (!entries.isEmpty()
            && (entries.size() >= maxEntries || bytes + entryBytes > maxBytes)) {
            Iterator<Map.Entry<Key, Entry>> iterator = entries.entrySet().iterator();
            Entry oldest = iterator.next().getValue();
            iterator.remove();
            bytes -= oldest.bytes();
            evictions.increment();
        }
        entries.put(key, new Entry(snapshot, clock.instant().plus(ttl), entryBytes));
        bytes += entryBytes;
    }

    private JsonNode peek(Key key) {
        synchronized (entries) {
            Entry cached = entries.get(key);
            if (cached == null) {
                return null;
            }
            if (!clock.instant().isBefore(cached.expiresAt())) {
                remove(key, cached);
                return null;
            }
            return cached.value().deepCopy();
        }
    }

    private void remove(Key key, Entry entry) {
        if (entries.remove(key, entry)) {
            bytes -= entry.bytes();
        }
    }

    private long generation(Key key) {
        return invalidationGenerations.getOrDefault(partition(key.kind(), null), 0L)
            + invalidationGenerations.getOrDefault(partition(key.kind(), key.source()), 0L)
            + invalidationGenerations.getOrDefault(
                instrumentPartition(key.kind(), key.market(), null, key.instrumentKey()),
                0L
            )
            + invalidationGenerations.getOrDefault(
                instrumentPartition(
                    key.kind(), key.market(), key.source(), key.instrumentKey()
                ),
                0L
            );
    }

    private String partition(Kind kind, String source) {
        return kind.name() + "\u0000" + (source == null ? "*" : source);
    }

    private String instrumentPartition(
        Kind kind,
        String market,
        String source,
        String instrumentKey
    ) {
        return partition(kind, source) + "\u0000" + market + "\u0000" + instrumentKey;
    }
    private JsonNode await(CompletableFuture<JsonNode> future) {
        try {
            return future.get().deepCopy();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Waiting for a market-data cache load was interrupted.", exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("A shared market-data cache load failed.", cause);
        }
    }

    private void validateLoad(Key key, Duration ttl, Supplier<JsonNode> loader) {
        Objects.requireNonNull(key, "A cache key is required.");
        Objects.requireNonNull(ttl, "A cache lifetime is required.");
        Objects.requireNonNull(loader, "A cache loader is required.");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Market-data cache lifetime must be positive.");
        }
    }
}
