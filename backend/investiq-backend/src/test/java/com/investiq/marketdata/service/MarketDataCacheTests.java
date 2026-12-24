package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MarketDataCacheTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void cachesBySourceAndVersionAndReturnsDefensiveCopies() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        MarketDataCache cache = new MarketDataCache(clock, 8, 4096);
        MarketDataCache.Key key = key("YAHOO_QUERY", "v1", "PUBLIC");
        AtomicInteger loads = new AtomicInteger();

        JsonNode first = cache.getOrLoad(key, Duration.ofHours(1), () -> {
            loads.incrementAndGet();
            return mapper.createObjectNode().put("value", "original");
        });
        ((com.fasterxml.jackson.databind.node.ObjectNode) first).put("value", "mutated");
        JsonNode second = cache.getOrLoad(key, Duration.ofHours(1), () -> {
            loads.incrementAndGet();
            return mapper.createObjectNode().put("value", "unexpected");
        });

        assertThat(second.path("value").asText()).isEqualTo("original");
        assertThat(loads).hasValue(1);
        assertThat(cache.stats().hits()).isEqualTo(1);
        assertThat(cache.stats().misses()).isEqualTo(1);
    }

    @Test
    void expirationAndSourceInvalidationDoNotClearUnrelatedSources() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        MarketDataCache cache = new MarketDataCache(clock, 8, 4096);
        MarketDataCache.Key yahoo = key("YAHOO_QUERY", "v1", "PUBLIC");
        MarketDataCache.Key upstox = key("UPSTOX_OPTIONS", "v1", "PUBLIC");
        cache.put(yahoo, mapper.createObjectNode().put("value", 1), Duration.ofMinutes(1));
        cache.put(upstox, mapper.createObjectNode().put("value", 2), Duration.ofMinutes(1));

        cache.invalidate(MarketDataCache.Kind.ENRICHMENT, "YAHOO_QUERY");
        assertThat(cache.get(yahoo)).isNull();
        assertThat(cache.get(upstox).path("value").asInt()).isEqualTo(2);

        clock.advance(Duration.ofMinutes(2));
        assertThat(cache.get(upstox)).isNull();
    }

    @Test
    void deduplicatesConcurrentLoads() throws Exception {
        MarketDataCache cache = new MarketDataCache(
            Clock.systemUTC(),
            8,
            4096
        );
        MarketDataCache.Key key = key("UPSTOX", "v2", "PUBLIC");
        CountDownLatch loaderEntered = new CountDownLatch(1);
        CountDownLatch finishLoader = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        AtomicInteger loads = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> cache.getOrLoad(key, Duration.ofMinutes(1), () -> {
                loads.incrementAndGet();
                loaderEntered.countDown();
                await(finishLoader);
                return mapper.createObjectNode().put("value", 7);
            }));
            assertThat(loaderEntered.await(3, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> {
                secondStarted.countDown();
                return cache.getOrLoad(key, Duration.ofMinutes(1), () -> {
                    loads.incrementAndGet();
                    return mapper.createObjectNode().put("value", 9);
                });
            });
            assertThat(secondStarted.await(3, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (cache.stats().deduplicatedLoads() == 0 && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertThat(cache.stats().deduplicatedLoads()).isEqualTo(1);
            finishLoader.countDown();

            assertThat(first.get(3, TimeUnit.SECONDS).path("value").asInt()).isEqualTo(7);
            assertThat(second.get(3, TimeUnit.SECONDS).path("value").asInt()).isEqualTo(7);
            assertThat(loads).hasValue(1);
            assertThat(cache.stats().deduplicatedLoads()).isEqualTo(1);
        } finally {
            finishLoader.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void invalidationDuringLoadDoesNotPublishStaleValue() throws Exception {
        MarketDataCache cache = new MarketDataCache(Clock.systemUTC(), 8, 4096);
        MarketDataCache.Key key = key("YAHOO_QUERY", "v1", "PUBLIC");
        CountDownLatch loaderEntered = new CountDownLatch(1);
        CountDownLatch finishLoader = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var load = pool.submit(() -> cache.getOrLoad(
                key,
                Duration.ofMinutes(1),
                () -> {
                    loaderEntered.countDown();
                    await(finishLoader);
                    return mapper.createObjectNode().put("value", "stale");
                }
            ));
            assertThat(loaderEntered.await(3, TimeUnit.SECONDS)).isTrue();
            cache.invalidateInstrument(
                key.kind(),
                key.market(),
                key.source(),
                key.instrumentKey()
            );
            finishLoader.countDown();

            assertThatThrownBy(() -> load.get(3, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(cache.get(key)).isNull();
        } finally {
            finishLoader.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void boundsMemoryAndKeepsAccountScopesSeparate() {
        MarketDataCache cache = new MarketDataCache(
            Clock.systemUTC(),
            1,
            128
        );
        MarketDataCache.Key accountOne = key("RESEARCH", "v1", "account-one");
        MarketDataCache.Key accountTwo = key("RESEARCH", "v1", "account-two");
        cache.put(
            accountOne,
            mapper.createObjectNode().put("value", "one"),
            Duration.ofHours(1)
        );
        assertThat(cache.get(accountTwo)).isNull();
        cache.put(
            accountTwo,
            mapper.createObjectNode().put("value", "two"),
            Duration.ofHours(1)
        );

        assertThat(cache.get(accountOne)).isNull();
        assertThat(cache.get(accountTwo).path("value").asText()).isEqualTo("two");
        assertThat(cache.stats().entries()).isEqualTo(1);
        assertThat(cache.stats().bytes()).isLessThanOrEqualTo(128);
        assertThat(cache.stats().evictions()).isEqualTo(1);
    }

    @Test
    void retainsExpiredLastSuccessfulValueWhenRefreshFails() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        MarketDataCache cache = new MarketDataCache(clock, 8, 4096);
        MarketDataCache.Key key = key("INVESTIQ_JAVA", "publication-1", "PUBLIC");
        cache.put(key, mapper.createObjectNode().put("value", "last-good"), Duration.ofMinutes(1));
        clock.advance(Duration.ofMinutes(2));

        MarketDataCache.LoadResult result = cache.getOrLoadWithStatus(
            key,
            Duration.ofMinutes(1),
            () -> {
                throw new IllegalStateException("Synthetic isolated-store outage.");
            },
            true
        );

        assertThat(result.value().path("value").asText()).isEqualTo("last-good");
        assertThat(result.status()).isEqualTo("STALE");
        assertThat(cache.get(key)).isNull();
    }

    private MarketDataCache.Key key(String source, String version, String scope) {
        return new MarketDataCache.Key(
            MarketDataCache.Kind.ENRICHMENT,
            "XNSE",
            source,
            "XNSE|ISIN:INE0000000001",
            version,
            scope
        );
    }

    private void await(CountDownLatch latch) {
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synthetic cache loader timed out.");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Synthetic cache loader was interrupted.", exception);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }
    }
}
