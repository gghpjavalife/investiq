package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MarketDataPipelineServiceTests {
    private static final String FIRST_KEY = "NSE_EQ|INE000000001";
    private static final String SECOND_KEY = "NSE_EQ|INE000000002";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(
        Instant.parse("2026-01-06T12:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void repeatedCatalogSyncSkipsUnchangedWrites() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);

        assertThat(service.execute("instrument-catalog-sync")).isEqualTo(1);
        assertThat(service.execute("instrument-catalog-sync")).isZero();
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.INSTRUMENT_CATALOG))
            .hasSize(1);
        assertThat(store.checkpoint("UPSTOX+BSE", MarketDataPipelineDataset.INSTRUMENT_CATALOG)
            .path("running").asBoolean()).isFalse();
        assertThat(store.yahooMappingMarkerClears).isEqualTo(1);
    }

    @Test
    void catalogSyncPersistsAuthoritativeFnoMasterVersionInCheckpoint() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));

        service(new FakeSource(mapper), store, 10).execute("instrument-catalog-sync");

        assertThat(store.checkpoint(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG
        ).path("source_version").asText())
            .isEqualTo("UPSTOX_NSE_FO_MASTER_V1");
    }

    @Test
    void scheduledQuoteSyncRefreshesEvenWhenItsCheckpointIsFresh() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);

        assertThat(service.execute("market-quotes-sync")).isEqualTo(1);
        assertThat(service.executeScheduled("market-quotes-sync")).isZero();

        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(2);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("running").asBoolean()).isFalse();
    }

    @Test
    void scheduledNonQuoteSyncStillSkipsFreshData() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);

        assertThat(service.execute("instrument-catalog-sync")).isEqualTo(1);
        assertThat(service.executeScheduled("instrument-catalog-sync")).isZero();

        assertThat(store.datasetRows.get(MarketDataPipelineDataset.INSTRUMENT_CATALOG))
            .hasSize(1);
    }

    @Test
    void unsupportedStandaloneCalculationAndCacheJobsHaveNoPipelineAdapter() {
        MarketDataPipelineService service = service(
            new FakeSource(mapper),
            new FakeStore(mapper, List.of(instrument(FIRST_KEY))),
            10
        );

        for (String jobKey : List.of(
            "technical-features",
            "jev-decisions",
            "market-data-cache-sync",
            "market-data-refresh"
        )) {
            assertThat(service.supports(jobKey)).isFalse();
            assertThatThrownBy(() -> service.executeScheduled(jobKey))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No source synchronization task is registered");
        }
    }

    @Test
    void historySyncMergesOverlapWithoutDroppingOlderCandles() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        ArrayNode previous = mapper.createArrayNode();
        LocalDate firstDate = LocalDate.parse("2025-01-01");
        for (int index = 0; index < 258; index++) {
            previous.add(candle(firstDate.plusDays(index).toString(), "12.3400"));
        }
        previous.add(candle("2025-12-31", "12.3400"));
        previous.add(candle("2026-01-02", "13.5000"));
        store.histories.put(FIRST_KEY, previous);
        FakeSource source = new FakeSource(mapper);
        source.history = List.of(candle("2026-01-02", "13.7500"), candle("2026-01-05", "14.0000"));

        int changed = service(source, store, 10).execute("equity-history-sync");

        JsonNode result = store.histories.get(FIRST_KEY);
        assertThat(changed).isEqualTo(1);
        assertThat(result).hasSize(261);
        assertThat(result.get(0).path("close").asText()).isEqualTo("12.3400");
        assertThat(result.get(259).path("close").asText()).isEqualTo("13.7500");
        assertThat(result.get(260).path("trade_date").asText()).isEqualTo("2026-01-05");
        assertThat(source.lastHistoryFromDate).isEqualTo(LocalDate.parse("2025-12-30"));
    }

    @Test
    void failureResumesAtDurableCursorAndDoesNotRepeatCompletedPage() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        source.failOnKey = SECOND_KEY;
        MarketDataPipelineService service = service(source, store, 1);

        assertThatThrownBy(() -> service.execute("market-quotes-sync"))
            .isInstanceOf(IllegalStateException.class);
        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("cursor").asText()).isEqualTo(FIRST_KEY);

        source.failOnKey = null;
        assertThat(service.execute("market-quotes-sync")).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(SECOND_KEY)).isEqualTo(2);
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES)).hasSize(2);
    }

    @Test
    void staleCheckpointRestartsFromTheBeginningInsteadOfSkippingEarlierInstruments() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        store.checkpoints.put(
            "UPSTOX:" + MarketDataPipelineDataset.EQUITY_QUOTES,
            mapper.createObjectNode()
                .put("running", true)
                .put("cursor", FIRST_KEY)
                .put("checkpoint_updated_at", clock.instant().minus(Duration.ofDays(2)).toString())
        );
        FakeSource source = new FakeSource(mapper);

        service(source, store, 10).execute("market-quotes-sync");

        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(SECOND_KEY)).isEqualTo(1);
    }

    @Test
    void historyFailureResumesAfterLastPersistedInstrument() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        LocalDate firstDate = LocalDate.parse("2025-01-01");
        List<JsonNode> initialCandles = new ArrayList<>();
        for (int index = 0; index < 260; index++) {
            initialCandles.add(candle(firstDate.plusDays(index).toString(), "10.1234"));
        }
        source.history = initialCandles;
        source.failHistoryOnKey = SECOND_KEY;
        MarketDataPipelineService service = service(source, store, 2);

        assertThatThrownBy(() -> service.execute("equity-history-sync"))
            .isInstanceOf(IllegalStateException.class);
        assertThat(source.historyFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.historyFetchCount.get(SECOND_KEY)).isEqualTo(1);
        assertThat(store.histories).containsKey(FIRST_KEY).doesNotContainKey(SECOND_KEY);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_HISTORY)
            .path("cursor").asText()).isEqualTo(FIRST_KEY);

        source.failHistoryOnKey = null;
        assertThat(service.execute("equity-history-sync")).isEqualTo(1);
        assertThat(source.historyFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.historyFetchCount.get(SECOND_KEY)).isEqualTo(2);
        assertThat(store.histories).containsKeys(FIRST_KEY, SECOND_KEY);
    }

    @Test
    void insufficientHistoryIsPreservedAndMarkedInsteadOfFailingTheInstrument() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        LocalDate firstDate = LocalDate.parse("2025-01-01");
        List<JsonNode> initialCandles = new ArrayList<>();
        for (int index = 0; index < 259; index++) {
            initialCandles.add(candle(firstDate.plusDays(index).toString(), "10.1234"));
        }
        source.history = initialCandles;

        assertThat(service(source, store, 10).execute("equity-history-sync")).isEqualTo(1);
        assertThat(store.histories).containsKey(FIRST_KEY);
        assertThat(store.insufficientHistoryMarkers).containsKey(FIRST_KEY);
        assertThat(store.insufficientHistoryMarkers.get(FIRST_KEY))
            .containsExactly(259, 260);
    }

    @Test
    void exactly260ValidBarsDoesNotMarkInsufficientHistory() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        LocalDate firstDate = LocalDate.parse("2025-01-01");
        List<JsonNode> initialCandles = new ArrayList<>();
        for (int index = 0; index < 260; index++) {
            initialCandles.add(candle(firstDate.plusDays(index).toString(), "10.1234"));
        }
        source.history = initialCandles;

        assertThat(service(source, store, 10).execute("equity-history-sync")).isEqualTo(1);
        assertThat(store.insufficientHistoryMarkers).doesNotContainKey(FIRST_KEY);
    }

    @Test
    void incompleteProviderBatchIsNotWrittenOrMarkedSuccessful() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        source.omitQuotes = true;

        assertThatThrownBy(() -> service(source, store, 10).execute("market-quotes-sync"))
            .isInstanceOf(RetryableMarketDataException.class)
            .hasMessageContaining("returned 0 of 1");

        assertThat(store.datasetRows.getOrDefault(
            MarketDataPipelineDataset.EQUITY_QUOTES,
            Map.of()
        )).isEmpty();
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("running").asBoolean()).isTrue();
    }

    @Test
    void partialQuoteBatchPersistsCompletedRecordsAndRetriesOnlyMissingInstruments() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        source.omitQuoteKey = SECOND_KEY;
        MarketDataPipelineService service = service(source, store, 2);

        assertThatThrownBy(() -> service.execute("market-quotes-sync"))
            .isInstanceOf(RetryableMarketDataException.class)
            .hasMessageContaining("omitted instruments");
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES))
            .containsKey(FIRST_KEY)
            .doesNotContainKey(SECOND_KEY);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("completed_keys").get(0).asText()).isEqualTo(FIRST_KEY);

        source.omitQuoteKey = null;
        assertThat(service.execute("market-quotes-sync")).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(SECOND_KEY)).isEqualTo(2);
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES))
            .containsKeys(FIRST_KEY, SECOND_KEY);
    }

    @Test
    void priorityEnrichmentUsesSeparateCheckpointAndRefreshesOnlyExpiredSources() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        store.freshEnrichment
            .computeIfAbsent("UPSTOX_OPTIONS", ignored -> new java.util.HashSet<>())
            .add(FIRST_KEY);
        store.freshEnrichment
            .computeIfAbsent("YAHOO_QUERY", ignored -> new java.util.HashSet<>())
            .add(SECOND_KEY);
        FakeSource source = new FakeSource(mapper);

        var result = service(source, store, 10).refreshPriorityEnrichment(
            List.of(FIRST_KEY, SECOND_KEY),
            "publication-1",
            "priority-1"
        );

        assertThat(result.selected()).isEqualTo(2);
        assertThat(result.due()).isEqualTo(2);
        assertThat(result.refreshed()).isEqualTo(2);
        assertThat(result.failures()).isZero();
        assertThat(result.publicationPending()).isTrue();
        assertThat(source.enrichmentFetchCount)
            .containsEntry("UPSTOX_OPTIONS:" + SECOND_KEY, 1)
            .containsEntry("YAHOO_QUERY:" + FIRST_KEY, 1)
            .doesNotContainKeys(
                "UPSTOX_OPTIONS:" + FIRST_KEY,
                "YAHOO_QUERY:" + SECOND_KEY
            );
        assertThat(store.checkpoint(
            "INVESTIQ_PRIORITY_STAGE3",
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT
        ).path("idempotency_key").asText()).isEqualTo("priority-1");
        assertThat(store.checkpoint(
            "UPSTOX_OPTIONS",
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT
        )).isNull();
    }

    @Test
    void priorityEnrichmentRetainsSuccessAndRetriesOnlyFailedSymbol() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        FakeSource source = new FakeSource(mapper);
        source.enrichmentFailures
            .computeIfAbsent("UPSTOX_OPTIONS", ignored -> new java.util.HashSet<>())
            .add(FIRST_KEY);
        MarketDataPipelineService service = service(source, store, 10);

        var first = service.refreshPriorityEnrichment(
            List.of(FIRST_KEY, SECOND_KEY), "publication-1", "priority-1"
        );

        assertThat(first.failures()).isEqualTo(1);
        assertThat(first.publicationPending()).isTrue();
        assertThat(store.freshEnrichment.get("UPSTOX_OPTIONS"))
            .contains(SECOND_KEY)
            .doesNotContain(FIRST_KEY);
        source.enrichmentFailures.get("UPSTOX_OPTIONS").clear();

        var resumed = service.refreshPriorityEnrichment(
            List.of(FIRST_KEY, SECOND_KEY), "publication-1", "priority-2"
        );

        assertThat(resumed.failures()).isZero();
        assertThat(resumed.due()).isEqualTo(1);
        assertThat(source.enrichmentFetchCount)
            .containsEntry("UPSTOX_OPTIONS:" + FIRST_KEY, 2)
            .containsEntry("UPSTOX_OPTIONS:" + SECOND_KEY, 1)
            .containsEntry("YAHOO_QUERY:" + FIRST_KEY, 1)
            .containsEntry("YAHOO_QUERY:" + SECOND_KEY, 1);
        service.completePriorityPublication("priority-2");
        assertThat(store.checkpoint(
            "INVESTIQ_PRIORITY_STAGE3",
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT
        ).path("publication_pending").asBoolean()).isFalse();
    }

    @Test
    void weeklyAndPriorityEnrichmentShareAnExclusiveLease() throws Exception {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        source.fetchStarted = new CountDownLatch(1);
        source.releaseFetch = new CountDownLatch(1);
        MarketDataPipelineService service = service(source, store, 10);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> service.refreshPriorityEnrichment(
                List.of(FIRST_KEY), "publication-1", "priority-1"
            ));
            assertThat(source.fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.execute("upstox-options-enrichment-sync"))
                .isInstanceOf(RetryableMarketDataException.class)
                .hasMessageContaining("Stage 3 run is active");
            source.releaseFetch.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).failures()).isZero();
        } finally {
            source.releaseFetch.countDown();
            executor.shutdownNow();
        }
    }

    private MarketDataPipelineService service(
        FakeSource source,
        FakeStore store,
        int batchSize
    ) {
        return new MarketDataPipelineService(
            source,
            store,
            new MarketHoursService(new WeekdayOnlyMarketHolidayCalendar(), clock),
            mapper,
            clock,
            batchSize
        );
    }

    private MarketDataInstrument instrument(String key) {
        return new MarketDataInstrument(key, key.substring(key.indexOf('|') + 1),
            "NSE", "XNSE", "{}", "{}");
    }

    private ObjectNode candle(String date, String close) {
        ObjectNode node = mapper.createObjectNode();
        node.put("trade_date", date);
        node.put("open", close);
        node.put("high", close);
        node.put("low", close);
        node.put("close", close);
        node.put("volume", "1000");
        return node;
    }

    private static final class FakeSource implements MarketDataPipelineSource {
        private final ObjectMapper mapper;
        private final Map<String, Integer> quoteFetchCount = new LinkedHashMap<>();
        private final Map<String, Integer> historyFetchCount = new LinkedHashMap<>();
        private final Map<String, Integer> enrichmentFetchCount = new LinkedHashMap<>();
        private final Map<String, Set<String>> enrichmentFailures = new LinkedHashMap<>();
        private List<JsonNode> history = List.of();
        private CountDownLatch fetchStarted;
        private CountDownLatch releaseFetch;
        private String failOnKey;
        private String failHistoryOnKey;
        private LocalDate lastHistoryFromDate;
        private boolean omitQuotes;
        private String omitQuoteKey;

        private FakeSource(ObjectMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public String sourceName(MarketDataPipelineDataset dataset) {
            return dataset == MarketDataPipelineDataset.INSTRUMENT_CATALOG
                ? "UPSTOX+BSE"
                : dataset == MarketDataPipelineDataset.MACRO_CONTEXT
                    ? "YAHOO_FINANCE" : "UPSTOX";
        }

        @Override
        public boolean supports(MarketDataPipelineDataset dataset) {
            return true;
        }

        @Override
        public boolean supports(
            MarketDataPipelineDataset dataset,
            String recordSource
        ) {
            return dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
                ? Set.of("UPSTOX_OPTIONS", "YAHOO_QUERY").contains(recordSource)
                : supports(dataset);
        }

        @Override
        public List<MarketDataPipelineRecord> fetchSource(
            MarketDataPipelineDataset dataset,
            String recordSource,
            List<MarketDataInstrument> instruments,
            LocalDate fromDate,
            LocalDate toDate
        ) {
            if (dataset != MarketDataPipelineDataset.RESEARCH_ENRICHMENT) {
                return MarketDataPipelineSource.super.fetchSource(
                    dataset, recordSource, instruments, fromDate, toDate
                );
            }
            MarketDataInstrument instrument = instruments.get(0);
            String fetchKey = recordSource + ":" + instrument.instrumentKey();
            enrichmentFetchCount.merge(fetchKey, 1, Integer::sum);
            if (fetchStarted != null) {
                fetchStarted.countDown();
                try {
                    if (!releaseFetch.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "Synthetic enrichment fixture timed out."
                        );
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Synthetic enrichment was interrupted.",
                        exception
                    );
                }
            }
            if (enrichmentFailures.getOrDefault(recordSource, Set.of())
                .contains(instrument.instrumentKey())) {
                throw new MarketDataPartialFetchException(
                    instrument.instrumentKey(),
                    List.of(),
                    new IllegalStateException("Synthetic enrichment failure.")
                );
            }
            ObjectNode payload = mapper.createObjectNode().put("status", "OK");
            return List.of(new MarketDataPipelineRecord(
                instrument.instrumentKey(),
                instrument.instrumentKey(),
                instrument.ticker(),
                instrument.exchange(),
                instrument.mic(),
                payload,
                Instant.parse("2026-01-06T12:00:00Z"),
                Instant.parse("2026-01-13T12:00:00Z"),
                "synthetic",
                recordSource
            ));
        }

        @Override
        public List<MarketDataPipelineRecord> fetch(
            MarketDataPipelineDataset dataset,
            List<MarketDataInstrument> instruments,
            LocalDate fromDate,
            LocalDate toDate
        ) {
            if (dataset == MarketDataPipelineDataset.INSTRUMENT_CATALOG) {
                ObjectNode payload = mapper.createObjectNode();
                payload.put("instrument_key", FIRST_KEY);
                payload.put("segment", "NSE_EQ");
                payload.put("instrument_type", "EQ");
                payload.put("isin", "INE000000001");
                payload.put("trading_symbol", "TEST");
                return List.of(new MarketDataPipelineRecord(
                    FIRST_KEY,
                    FIRST_KEY,
                    "TEST",
                    "NSE",
                    "XNSE",
                    payload,
                    Instant.parse("2026-01-06T12:00:00Z"),
                    null,
                    "UPSTOX_NSE_FO_MASTER_V1"
                ));
            }
            if (dataset == MarketDataPipelineDataset.EQUITY_HISTORY) {
                lastHistoryFromDate = fromDate;
                MarketDataInstrument instrument = instruments.get(0);
                historyFetchCount.merge(instrument.instrumentKey(), 1, Integer::sum);
                if (instrument.instrumentKey().equals(failHistoryOnKey)) {
                    throw new IllegalStateException("synthetic history failure");
                }
                ArrayNode candles = mapper.createArrayNode();
                history.forEach(candles::add);
                return List.of(new MarketDataPipelineRecord(
                    instrument.instrumentKey(),
                    instrument.instrumentKey(),
                    instrument.ticker(),
                    instrument.exchange(),
                    instrument.mic(),
                    candles,
                    Instant.parse("2026-01-06T12:00:00Z"),
                    null,
                    null
                ));
            }
            if (dataset == MarketDataPipelineDataset.EQUITY_QUOTES) {
                if (omitQuotes) {
                    return List.of();
                }
                List<MarketDataPipelineRecord> results = new ArrayList<>();
                for (MarketDataInstrument instrument : instruments) {
                    quoteFetchCount.merge(instrument.instrumentKey(), 1, Integer::sum);
                    if (instrument.instrumentKey().equals(failOnKey)) {
                        throw new IllegalStateException("synthetic provider failure");
                    }
                    if (instrument.instrumentKey().equals(omitQuoteKey)) {
                        continue;
                    }
                    ObjectNode payload = mapper.createObjectNode();
                    payload.put("last_price", "12.3400");
                    payload.put("timestamp", "2026-01-06T12:00:00Z");
                    results.add(new MarketDataPipelineRecord(
                        instrument.instrumentKey(),
                        instrument.instrumentKey(),
                        instrument.ticker(),
                        instrument.exchange(),
                        instrument.mic(),
                        payload,
                        Instant.parse("2026-01-06T12:00:00Z"),
                        null,
                        null
                    ));
                }
                return results;
            }
            if (dataset == MarketDataPipelineDataset.MACRO_CONTEXT) {
                return List.of(record("NSEI", mapper.createObjectNode().put("close", "100")));
            }
            return List.of();
        }

        private MarketDataPipelineRecord record(String key, JsonNode payload) {
            return new MarketDataPipelineRecord(
                key, key, "TEST", "NSE", "XNSE", payload,
                Instant.parse("2026-01-06T12:00:00Z"), null, null
            );
        }
    }

    private static final class FakeStore implements MarketDataPipelineStore {
        private final ObjectMapper mapper;
        private final List<MarketDataInstrument> instruments;
        private final Map<MarketDataPipelineDataset, Map<String, String>> hashes =
            new LinkedHashMap<>();
        private final Map<MarketDataPipelineDataset, Map<String, JsonNode>> datasetRows =
            new LinkedHashMap<>();
        private final Map<String, JsonNode> checkpoints = new LinkedHashMap<>();
        private final Map<String, JsonNode> histories = new LinkedHashMap<>();
        private final Map<String, Set<String>> freshEnrichment = new LinkedHashMap<>();
        private final Map<String, int[]> insufficientHistoryMarkers = new LinkedHashMap<>();
        private int yahooMappingMarkerClears;

        private FakeStore(ObjectMapper mapper, List<MarketDataInstrument> instruments) {
            this.mapper = mapper;
            this.instruments = instruments;
        }

        @Override
        public void markHistoryInsufficient(
            String instrumentKey,
            int validBarCount,
            int requiredBarCount
        ) {
            insufficientHistoryMarkers.put(
                instrumentKey,
                new int[]{validBarCount, requiredBarCount}
            );
        }

        @Override
        public void clearYahooMappingUnavailableMarkers() {
            yahooMappingMarkerClears++;
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return instruments.stream()
                .filter(instrument -> instrument.instrumentKey().compareTo(cursor) > 0)
                .limit(limit)
                .toList();
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsByKeys(List<String> keys) {
            Set<String> requested = Set.copyOf(keys);
            return instruments.stream()
                .filter(instrument -> requested.contains(instrument.instrumentKey()))
                .toList();
        }

        @Override
        public Set<String> loadFreshEnrichmentKeys(
            String source,
            List<String> keys,
            Instant now
        ) {
            return freshEnrichment.getOrDefault(source, Set.of()).stream()
                .filter(keys::contains)
                .collect(java.util.stream.Collectors.toSet());
        }

        @Override
        public JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset) {
            return checkpoints.get(source + ":" + dataset);
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            Map<String, JsonNode> result = new LinkedHashMap<>();
            keys.forEach(key -> {
                if (histories.containsKey(key)) {
                    result.put(key, histories.get(key));
                }
            });
            return result;
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            Map<String, String> tableHashes =
                hashes.computeIfAbsent(dataset, ignored -> new LinkedHashMap<>());
            Map<String, JsonNode> tableRows =
                datasetRows.computeIfAbsent(dataset, ignored -> new LinkedHashMap<>());
            int changed = 0;
            for (MarketDataPipelineRecord record : records) {
                String hash = record.payload().toString();
                String rowKey = dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
                    ? record.sourceOverride() + ":" + record.key()
                    : record.key();
                if (!hash.equals(tableHashes.put(rowKey, hash))) {
                    changed++;
                    tableRows.put(rowKey, record.payload().deepCopy());
                }
                if (dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT) {
                    freshEnrichment.computeIfAbsent(
                        record.sourceOverride(), ignored -> new java.util.HashSet<>()
                    ).add(record.instrumentKey());
                }
                if (dataset == MarketDataPipelineDataset.EQUITY_HISTORY) {
                    histories.put(record.instrumentKey(), record.payload().deepCopy());
                }
            }
            return changed;
        }

        @Override
        public void saveCheckpoint(
            String source,
            MarketDataPipelineDataset dataset,
            String status,
            JsonNode checkpoint,
            String sourceVersion,
            String contentHash
        ) {
            ObjectNode value = checkpoint == null
                ? mapper.createObjectNode()
                : (ObjectNode) checkpoint.deepCopy();
            value.put("status", status);
            if (sourceVersion != null) {
                value.put("source_version", sourceVersion);
            }
            checkpoints.put(source + ":" + dataset, value);
        }

        private JsonNode checkpoint(String source, MarketDataPipelineDataset dataset) {
            return checkpoints.get(source + ":" + dataset);
        }
    }
}
