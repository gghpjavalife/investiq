package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;

class MarketDataPipelineServiceTests {
    private static final String FIRST_KEY = "NSE_EQ|INE000000001";
    private static final String SECOND_KEY = "NSE_EQ|INE000000002";
    private static final String THIRD_KEY = "NSE_EQ|INE000000003";
    private static final Instant CATALOG_LAST_SUCCEEDED_AT =
        Instant.parse("2026-01-05T00:00:00Z");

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
    void dependencyCheckpointMustBeSucceededAndNotRunning() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        MarketDataPipelineService service = service(new FakeSource(mapper), store, 10);

        assertThat(service.checkpointStatusForJob("instrument-catalog-sync"))
            .isEqualTo("NOT_STARTED");

        store.saveCheckpoint(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            "RUNNING",
            mapper.createObjectNode().put("running", true),
            null,
            null
        );
        assertThat(service.checkpointStatusForJob("instrument-catalog-sync"))
            .isEqualTo("RUNNING");

        store.saveCheckpoint(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            "SUCCEEDED",
            mapper.createObjectNode()
                .put("running", false)
                .put("completed_at", clock.instant().toString()),
            "catalog-v1",
            null
        );
        assertThat(service.checkpointStatusForJob("instrument-catalog-sync"))
            .isEqualTo("SUCCEEDED");

        store.saveCheckpoint(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            "SUCCEEDED",
            mapper.createObjectNode().put("running", false),
            "catalog-v2",
            null
        );
        assertThat(service.checkpointStatusForJob("instrument-catalog-sync"))
            .isEqualTo("INCOMPLETE");

        store.saveCheckpoint(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            "FAILED",
            mapper.createObjectNode().put("running", true),
            null,
            null
        );
        assertThat(service.checkpointStatusForJob("instrument-catalog-sync"))
            .isEqualTo("FAILED");
    }

    @Test
    void quoteSyncExcludesOnlyConfirmedClosedExchangeInstruments() {
        Clock sessionClock = Clock.fixed(
            Instant.parse("2026-01-06T04:00:00Z"),
            ZoneOffset.UTC
        );
        MarketTradingCalendarService calendar =
            new MarketTradingCalendarService(sessionClock);
        calendar.refresh(List.of(
            exchangeCalendar(MarketExchange.NSE, Set.of()),
            exchangeCalendar(MarketExchange.BSE, Set.of(LocalDate.parse("2026-01-06")))
        ));
        MarketDataInstrument bse = new MarketDataInstrument(
            "BSE_EQ|BSETEST",
            "BSETEST",
            "BSE",
            "XBOM",
            "{}",
            "{}",
            "SUCCEEDED",
            "catalog-test-v1",
            CATALOG_LAST_SUCCEEDED_AT
        );
        FakeSource source = new FakeSource(mapper);
        FakeStore store = new FakeStore(
            mapper,
            List.of(bse, instrument(FIRST_KEY))
        );
        MarketDataPipelineService service = new MarketDataPipelineService(
            source,
            store,
            new MarketHoursService(calendar, sessionClock),
            mapper,
            sessionClock,
            10
        );

        service.executeScheduled("market-quotes-sync");

        assertThat(source.quoteFetchCount).containsOnlyKeys(FIRST_KEY);
        assertThat(source.quoteFetchCount).containsEntry(FIRST_KEY, 1);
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
    void catalogSyncPreservesHistoryMarkersAndClearsOnlyObsoleteInsufficientMarker() {
        FakeStore store = new FakeStore(mapper, List.of(
            instrument(FIRST_KEY),
            instrument(SECOND_KEY),
            instrument(THIRD_KEY)
        ));
        store.markHistoryInsufficient(FIRST_KEY, 259, 260);
        store.markHistoryInsufficient(SECOND_KEY, 260, 260);
        ArrayNode sufficient = mapper.createArrayNode();
        LocalDate date = LocalDate.parse("2026-01-01");
        for (int index = 0; index < 260; index++) {
            sufficient.add(candle(date.plusDays(index).toString(), "12.3400"));
        }
        store.histories.put(SECOND_KEY, sufficient);
        store.markNoHistoryAvailable(THIRD_KEY, 0);

        service(new FakeSource(mapper), store, 10).execute("instrument-catalog-sync");

        assertThat(store.insufficientHistoryMarkers).containsKey(FIRST_KEY);
        assertThat(store.insufficientHistoryMarkers).doesNotContainKey(SECOND_KEY);
        assertThat(store.noHistoryMarkers).contains(THIRD_KEY);
        assertThat(store.insufficientHistoryMarkerClears).isEqualTo(1);
        assertThat(store.histories.get(SECOND_KEY)).hasSize(260);
        assertThat(store.historyAttestationInvalidations).isZero();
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
    void targetedQuoteRefreshProcessesOnlySelectedKeysAndPreservesFullCheckpoint() {
        List<String> keys = canonicalNseKeys(30);
        List<MarketDataInstrument> instruments = new ArrayList<>(
            keys.stream().map(this::instrument).toList()
        );
        instruments.add(instrument("NSE_EQ|INE999999999"));
        FakeStore store = new FakeStore(mapper, instruments);
        seedQuoteCheckpoint(store, "2026-01-05T11:59:00Z");
        JsonNode originalCheckpoint = store.checkpoint(
            "UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES
        ).deepCopy();
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);

        assertThat(service.executeScheduled("market-quotes-sync", keys)).isEqualTo(30);
        assertThat(service.executeScheduled("market-quotes-sync", keys)).isZero();

        assertThat(source.quoteFetchCount.keySet()).containsExactlyInAnyOrderElementsOf(keys);
        assertThat(source.quoteFetchCount.values()).containsOnly(2);
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES))
            .hasSize(30);
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES).keySet())
            .containsExactlyInAnyOrderElementsOf(keys);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES))
            .isEqualTo(originalCheckpoint);
        JsonNode targetedCheckpoint = store.checkpoint(
            MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE,
            MarketDataPipelineDataset.EQUITY_QUOTES
        );
        assertThat(targetedCheckpoint.path("instrument_keys").size()).isEqualTo(30);
        assertThat(targetedCheckpoint.path("base_source_version").asText())
            .isEqualTo(originalCheckpoint.path("source_version").asText());
    }

    @Test
    void targetedQuoteRefreshRejectsInvalidUnknownAndUnsupportedSelectionsBeforeFetch() {
        FakeSource source = new FakeSource(mapper);
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        MarketDataPipelineService service = service(source, store, 10);
        List<String> validKeys = canonicalNseKeys(1);

        assertThatThrownBy(() ->
            service.executeScheduled("market-quotes-sync", List.of())
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            service.executeScheduled("market-quotes-sync", List.of(validKeys.get(0), validKeys.get(0)))
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            service.executeScheduled("market-quotes-sync", List.of("bad-key"))
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            service.executeScheduled("instrument-catalog-sync", validKeys)
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            service.executeScheduled("market-quotes-sync", List.of("NSE_EQ|INE999999999"))
        ).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("active canonical");

        String inactiveKey = "NSE_EQ|INE888888888";
        FakeStore inactiveStore = new FakeStore(
            mapper,
            List.of(instrument(inactiveKey))
        );
        inactiveStore.inactiveCanonicalKeys.add(inactiveKey);
        FakeSource inactiveSource = new FakeSource(mapper);
        assertThatThrownBy(() ->
            service(inactiveSource, inactiveStore, 10)
                .executeScheduled("market-quotes-sync", List.of(inactiveKey))
        ).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("active canonical");
        assertThat(inactiveSource.quoteFetchCount).isEmpty();

        assertThat(source.quoteFetchCount).isEmpty();
        assertThat(store.upsertBatchSizes).doesNotContainKey(
            MarketDataPipelineDataset.EQUITY_QUOTES
        );
    }

    @Test
    void targetedQuoteRefreshRejectsProviderFailuresAndIncompleteOrDuplicateResponses() {
        List<String> keys = canonicalNseKeys(2);

        FakeSource failedSource = new FakeSource(mapper);
        failedSource.failOnKey = keys.get(1);
        FakeStore failedStore = new FakeStore(
            mapper, keys.stream().map(this::instrument).toList()
        );
        seedQuoteCheckpoint(failedStore, "2026-01-05T11:59:00Z");
        assertThatThrownBy(() ->
            service(failedSource, failedStore, 10)
                .executeScheduled("market-quotes-sync", keys)
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic provider failure");
        assertThat(failedStore.datasetRows)
            .doesNotContainKey(MarketDataPipelineDataset.EQUITY_QUOTES);

        FakeSource incompleteSource = new FakeSource(mapper);
        incompleteSource.omitQuoteKey = keys.get(1);
        FakeStore incompleteStore = new FakeStore(
            mapper, keys.stream().map(this::instrument).toList()
        );
        seedQuoteCheckpoint(incompleteStore, "2026-01-05T11:59:00Z");
        assertThatThrownBy(() ->
            service(incompleteSource, incompleteStore, 10)
                .executeScheduled("market-quotes-sync", keys)
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("exactly one quote");
        assertThat(incompleteStore.datasetRows)
            .doesNotContainKey(MarketDataPipelineDataset.EQUITY_QUOTES);

        FakeSource duplicateSource = new FakeSource(mapper);
        duplicateSource.duplicateQuoteRecord = true;
        FakeStore duplicateStore = new FakeStore(
            mapper, keys.stream().map(this::instrument).toList()
        );
        seedQuoteCheckpoint(duplicateStore, "2026-01-05T11:59:00Z");
        assertThatThrownBy(() ->
            service(duplicateSource, duplicateStore, 10)
                .executeScheduled("market-quotes-sync", keys)
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("unexpected or duplicate");
        assertThat(duplicateStore.datasetRows)
            .doesNotContainKey(MarketDataPipelineDataset.EQUITY_QUOTES);
    }

    @Test
    void targetedQuoteRefreshRejectsInconsistentFullQuoteSourceVersionBeforeFetch() {
        FakeSource source = new FakeSource(mapper);
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        ObjectNode checkpoint = mapper.createObjectNode()
            .put("running", false)
            .put("completed_at", "2026-01-05T11:59:00Z");
        store.saveCheckpoint(
            "UPSTOX",
            MarketDataPipelineDataset.EQUITY_QUOTES,
            "SUCCEEDED",
            checkpoint,
            "2026-01-05T12:00:00Z",
            null
        );

        assertThatThrownBy(() ->
            service(source, store, 10)
                .executeScheduled("market-quotes-sync", canonicalNseKeys(1))
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("source version is inconsistent");

        assertThat(source.quoteFetchCount).isEmpty();
        assertThat(store.datasetRows)
            .doesNotContainKey(MarketDataPipelineDataset.EQUITY_QUOTES);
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
    void historySyncPreservesExistingOverlapAndAddsMissingCandles() {
        FakeStore store = new FakeStore(mapper, List.of(
            instrument(FIRST_KEY),
            instrument("LEGACY_GGHP|LEGACY-1")
        ));
        ArrayNode previous = mapper.createArrayNode();
        LocalDate firstDate = LocalDate.parse("2025-01-01");
        for (int index = 0; index < 258; index++) {
            previous.add(candle(firstDate.plusDays(index).toString(), "12.3400"));
        }
        previous.add(candle("2025-12-31", "12.3400"));
        ObjectNode existingOverlap = candle("2026-01-02", "13.5000");
        previous.add(existingOverlap);
        store.histories.put(FIRST_KEY, previous);
        FakeSource source = new FakeSource(mapper);
        source.history = List.of(candle("2026-01-02", "13.7500"), candle("2026-01-05", "14.0000"));

        int changed = service(source, store, 10, 1).execute("equity-history-sync");

        JsonNode result = store.histories.get(FIRST_KEY);
        assertThat(changed).isEqualTo(1);
        assertThat(result).hasSize(261);
        assertThat(result.get(0).path("close").asText()).isEqualTo("12.3400");
        assertThat(result.get(259)).isEqualTo(existingOverlap);
        assertThat(result.get(260).path("trade_date").asText()).isEqualTo("2026-01-05");
        assertThat(source.lastHistoryFromDate).isEqualTo(LocalDate.parse("2025-12-30"));
        assertThat(source.historyFetchCount.keySet()).containsExactly(FIRST_KEY);
        assertThat(store.histories).doesNotContainKey("LEGACY_GGHP|LEGACY-1");
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_HISTORY)
            .path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_HISTORY)
            .path("running").asBoolean()).isFalse();
    }

    @Test
    void historySyncSelectsCanonicalInstrumentsAndCompletesItsCheckpoint() {
        FakeStore store = new FakeStore(mapper, List.of(
            instrument(FIRST_KEY),
            instrument("LEGACY_GGHP|LEGACY-1"),
            instrument(SECOND_KEY)
        ));
        FakeSource source = new FakeSource(mapper);
        source.history = List.of(candle("2026-01-05", "14.0000"));

        service(source, store, 10).execute("equity-history-sync");

        assertThat(source.historyFetchCount.keySet()).containsExactly(FIRST_KEY, SECOND_KEY);
        assertThat(store.histories.keySet()).containsExactly(FIRST_KEY, SECOND_KEY);
        JsonNode checkpoint = store.checkpoint(
            "UPSTOX",
            MarketDataPipelineDataset.EQUITY_HISTORY
        );
        assertThat(checkpoint.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(checkpoint.path("running").asBoolean()).isFalse();
        assertThat(checkpoint.path("source_version").asText())
            .isEqualTo(checkpoint.path("completed_at").asText());
    }

    @Test
    void ordinaryHistoryUsesFiveInstrumentWritesAndProgressesCheckpointPerBatch() {
        List<MarketDataInstrument> instruments = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int index = 1; index <= 12; index++) {
            String key = "NSE_EQ|HISTORY-" + String.format(Locale.ROOT, "%03d", index);
            keys.add(key);
            instruments.add(instrument(key));
        }
        FakeStore store = new FakeStore(mapper, instruments);
        FakeSource source = new FakeSource(mapper);
        source.history = List.of(candle("2026-01-05", "14.0000"));

        service(source, store, 25, 5).execute("equity-history-sync");

        assertThat(store.upsertBatchSizes.get(MarketDataPipelineDataset.EQUITY_HISTORY))
            .containsExactly(5, 5, 2);
        assertThat(store.historyCheckpointCursors)
            .containsExactly("", keys.get(4), keys.get(9), keys.get(11));
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_HISTORY)
            .path("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void logsHistoryWriteFailureWithBatchAndCursorContext() {
        FakeStore store = new FakeStore(mapper, List.of(
            instrument(FIRST_KEY),
            instrument(SECOND_KEY)
        ));
        store.historyUpsertFailure = new IllegalStateException("unsafe-test-message");
        FakeSource source = new FakeSource(mapper);
        source.history = List.of(candle("2026-01-05", "14.0000"));
        MarketDataPipelineService service = new MarketDataPipelineService(
            source,
            store,
            new MarketHoursService(new MarketTradingCalendarService(clock), clock),
            mapper,
            clock,
            new InMemoryJobExecutionRepository(),
            25,
            5,
            true
        );
        Logger logger = (Logger) LoggerFactory.getLogger(MarketDataPipelineService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThatThrownBy(() -> service.execute("equity-history-sync"))
                .isInstanceOf(IllegalStateException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        ILoggingEvent event = appender.list.stream()
            .filter(entry ->
                entry.getFormattedMessage().contains("pipeline_history_batch_failure")
            )
            .findFirst()
            .orElseThrow();
        assertThat(event.getFormattedMessage())
            .contains(
                "jobKey=equity-history-sync",
                "operation=upsert",
                "cursorBefore=",
                "cursorAfter=" + SECOND_KEY,
                "instrumentCount=2",
                "firstInstrumentKey=" + FIRST_KEY,
                "lastInstrumentKey=" + SECOND_KEY,
                "exceptionType=java.lang.IllegalStateException"
            )
            .doesNotContain("unsafe-test-message");
    }

    @Test
    void historyWriteBatchLimitDoesNotChangeQuoteBatches() {
        List<MarketDataInstrument> instruments = new ArrayList<>();
        for (int index = 1; index <= 7; index++) {
            instruments.add(instrument(
                "NSE_EQ|QUOTE-" + String.format(Locale.ROOT, "%03d", index)
            ));
        }
        FakeStore store = new FakeStore(mapper, instruments);
        FakeSource source = new FakeSource(mapper);

        service(source, store, 10, 2).execute("market-quotes-sync");

        assertThat(store.upsertBatchSizes.get(MarketDataPipelineDataset.EQUITY_QUOTES))
            .containsExactly(7);
        assertThat(source.quoteFetchCount).hasSize(7);
    }

    @Test
    void historyBackfillDryRunDoesNotCallProviderOrWrite() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);
        LocalDate fromDate = LocalDate.parse("2025-12-03");
        LocalDate toDate = LocalDate.parse("2025-12-08");

        var dryRun = service.dryRunHistoryBackfill(
            fromDate,
            toDate,
            List.of(FIRST_KEY)
        );

        assertThat(dryRun.selectedInstrumentCount()).isEqualTo(1);
        assertThat(dryRun.estimatedProviderRequests()).isEqualTo(1);
        assertThat(dryRun.expectedPersistenceBatches()).isEqualTo(1);
        assertThat(dryRun.expectedInvocations()).isEqualTo(1);
        assertThat(dryRun.checkpointIdentity()).contains(fromDate.toString())
            .contains(toDate.toString());
        assertThat(source.dailyHistoryV3Requests).isEmpty();
        assertThat(store.upsertSources).isEmpty();
        assertThat(store.checkpoints).isEmpty();
    }

    @Test
    void historyBackfillUsesCanonicalKeysAndPreservesExistingCandles() {
        ArrayNode existing = mapper.createArrayNode()
            .add(candle("2025-12-03", "12.34"));
        FakeStore store = new FakeStore(mapper, List.of(
            instrument(FIRST_KEY),
            instrument(SECOND_KEY),
            instrument("LEGACY_GGHP|LEGACY-1")
        ));
        store.histories.put(FIRST_KEY, existing);
        FakeSource source = new FakeSource(mapper);
        source.dailyHistoryV3ByKey.put(FIRST_KEY, List.of(
            candle("2025-12-02", "10.00"),
            candle("2025-12-03", "99.99"),
            candle("2025-12-04", "13.00"),
            candle("2025-12-09", "14.00")
        ));
        source.emptyDailyHistoryV3Keys.add(SECOND_KEY);
        LocalDate fromDate = LocalDate.parse("2025-12-03");
        LocalDate toDate = LocalDate.parse("2025-12-08");

        var result = service(source, store, 10).executeHistoryBackfill(
            fromDate,
            toDate,
            List.of(SECOND_KEY, FIRST_KEY)
        );

        assertThat(result.complete()).isTrue();
        assertThat(source.dailyHistoryV3Requests).containsExactly(FIRST_KEY, SECOND_KEY);
        assertThat(source.dailyHistoryV3FromDate).isEqualTo(fromDate);
        assertThat(source.dailyHistoryV3ToDate).isEqualTo(toDate);
        assertThat(store.canonicalSelectionCalls).isEqualTo(1);
        assertThat(store.lastHistoryReadSource).isEqualTo("UPSTOX");
        assertThat(store.upsertSources).containsOnly("UPSTOX");
        assertThat(store.histories.get(FIRST_KEY)).hasSize(2);
        assertThat(store.histories.get(FIRST_KEY).get(0).path("trade_date").asText())
            .isEqualTo("2025-12-03");
        assertThat(store.histories.get(FIRST_KEY).get(0).path("close").asText())
            .isEqualTo("12.34");
        assertThat(store.histories.get(FIRST_KEY).get(1).path("trade_date").asText())
            .isEqualTo("2025-12-04");
        assertThat(store.histories).doesNotContainKey(SECOND_KEY);
        assertThat(store.noHistoryMarkers).containsExactly(SECOND_KEY);
        assertThat(store.checkpoint(
            result.checkpointIdentity(),
            MarketDataPipelineDataset.EQUITY_HISTORY
        ).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(store.checkpoint(
            result.checkpointIdentity(),
            MarketDataPipelineDataset.EQUITY_HISTORY
        ).path("running").asBoolean()).isFalse();
        assertThat(store.checkpoints).doesNotContainKey(
            "UPSTOX:" + MarketDataPipelineDataset.EQUITY_HISTORY
        );
    }

    @Test
    void emptyHistoryBackfillDoesNotMarkAnInstrumentWithExistingCandlesUnavailable() {
        ArrayNode existing = mapper.createArrayNode()
            .add(candle("2025-12-03", "12.34"));
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        store.histories.put(FIRST_KEY, existing);
        FakeSource source = new FakeSource(mapper);
        source.emptyDailyHistoryV3Keys.add(FIRST_KEY);

        var result = service(source, store, 10).executeHistoryBackfill(
            LocalDate.parse("2025-12-04"),
            LocalDate.parse("2025-12-08"),
            List.of(FIRST_KEY)
        );

        assertThat(result.complete()).isTrue();
        assertThat(result.emptyResponsesThisInvocation()).isEqualTo(1);
        assertThat(source.dailyHistoryV3Requests).containsExactly(FIRST_KEY);
        assertThat(store.histories.get(FIRST_KEY)).isEqualTo(existing);
        assertThat(store.noHistoryMarkers).doesNotContain(FIRST_KEY);
    }

    @Test
    void failedHistoryBackfillDoesNotChangeCandlesOrCreateAvailabilityMarkers() {
        ArrayNode existing = mapper.createArrayNode()
            .add(candle("2025-12-03", "12.34"));
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        store.histories.put(FIRST_KEY, existing);
        FakeSource source = new FakeSource(mapper);
        source.failDailyHistoryV3OnKey = FIRST_KEY;
        MarketDataPipelineService service = service(source, store, 10);
        LocalDate fromDate = LocalDate.parse("2025-12-04");
        LocalDate toDate = LocalDate.parse("2025-12-08");
        var dryRun = service.dryRunHistoryBackfill(
            fromDate,
            toDate,
            List.of(FIRST_KEY)
        );

        assertThatThrownBy(() -> service.executeHistoryBackfill(
            fromDate,
            toDate,
            List.of(FIRST_KEY)
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic V3 request failure");

        assertThat(source.dailyHistoryV3Requests).containsExactly(FIRST_KEY);
        assertThat(store.histories.get(FIRST_KEY)).isEqualTo(existing);
        assertThat(store.upsertSources).isEmpty();
        assertThat(store.insufficientHistoryMarkers).doesNotContainKey(FIRST_KEY);
        assertThat(store.noHistoryMarkers).doesNotContain(FIRST_KEY);
        assertThat(store.checkpoint(
            dryRun.checkpointIdentity(),
            MarketDataPipelineDataset.EQUITY_HISTORY
        ).path("status").asText()).isEqualTo("FAILED");
    }

    @Test
    void historyBackfillResumesByRangeSpecificCheckpointWithoutRepeatingCompletedKeys() {
        List<MarketDataInstrument> instruments = java.util.stream.IntStream.range(1, 402)
            .mapToObj(index -> instrument(
                "NSE_EQ|BACKFILL" + String.format(Locale.ROOT, "%04d", index)
            ))
            .toList();
        List<String> keys = instruments.stream()
            .map(MarketDataInstrument::instrumentKey)
            .toList();
        FakeStore store = new FakeStore(mapper, instruments);
        FakeSource source = new FakeSource(mapper);
        source.emptyDailyHistoryV3Keys.addAll(keys);
        MarketDataPipelineService service = service(source, store, 10);
        LocalDate fromDate = LocalDate.parse("2025-12-03");
        LocalDate toDate = LocalDate.parse("2025-12-08");

        var firstRun = service.executeHistoryBackfill(fromDate, toDate, keys);
        var resumedDryRun = service.dryRunHistoryBackfill(fromDate, toDate, keys);
        var differentRangeDryRun = service.dryRunHistoryBackfill(
            fromDate,
            toDate.plusDays(1),
            keys
        );
        var resumedRun = service.executeHistoryBackfill(fromDate, toDate, keys);

        assertThat(firstRun.complete()).isFalse();
        assertThat(firstRun.providerRequestsThisInvocation()).isEqualTo(400);
        assertThat(firstRun.remainingProviderRequests()).isEqualTo(1);
        assertThat(resumedDryRun.checkpointStatus()).isEqualTo("RUNNING");
        assertThat(resumedDryRun.remainingProviderRequests()).isEqualTo(1);
        assertThat(resumedDryRun.resumeAfterInstrumentKey())
            .isEqualTo(keys.get(399));
        assertThat(differentRangeDryRun.checkpointStatus()).isEqualTo("NOT_STARTED");
        assertThat(differentRangeDryRun.resumeAfterInstrumentKey()).isEmpty();
        assertThat(resumedRun.complete()).isTrue();
        assertThat(resumedRun.providerRequestsThisInvocation()).isEqualTo(1);
        assertThat(source.dailyHistoryV3Requests).hasSize(401);
        assertThat(source.dailyHistoryV3Requests.subList(0, 400))
            .containsExactlyElementsOf(keys.subList(0, 400));
        assertThat(source.dailyHistoryV3Requests.get(400)).isEqualTo(keys.get(400));
        assertThat(store.noHistoryMarkers).containsExactlyElementsOf(keys);
    }

    @Test
    void historyBackfillRejectsLegacyAndDuplicateInstrumentKeysBeforeProviderCalls() {
        FakeStore store = new FakeStore(mapper, List.of(instrument(FIRST_KEY)));
        FakeSource source = new FakeSource(mapper);
        MarketDataPipelineService service = service(source, store, 10);
        LocalDate fromDate = LocalDate.parse("2025-12-03");
        LocalDate toDate = LocalDate.parse("2025-12-08");

        assertThatThrownBy(() -> service.dryRunHistoryBackfill(
            fromDate,
            toDate,
            List.of("LEGACY_GGHP|LEGACY-1")
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("canonical");
        assertThatThrownBy(() -> service.dryRunHistoryBackfill(
            fromDate,
            toDate,
            List.of(FIRST_KEY, FIRST_KEY)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicates");
        assertThat(source.dailyHistoryV3Requests).isEmpty();
        assertThat(store.canonicalSelectionCalls).isZero();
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
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("catalog_last_succeeded_at").asText())
            .isEqualTo(CATALOG_LAST_SUCCEEDED_AT.toString());

        source.failOnKey = null;
        assertThat(service.execute("market-quotes-sync")).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(FIRST_KEY)).isEqualTo(1);
        assertThat(source.quoteFetchCount.get(SECOND_KEY)).isEqualTo(2);
        assertThat(store.datasetRows.get(MarketDataPipelineDataset.EQUITY_QUOTES)).hasSize(2);
    }

    @Test
    void quoteResumeRestartsFromStartWhenCatalogFingerprintIsMissing() {
        FakeStore store = new FakeStore(
            mapper,
            List.of(instrument(FIRST_KEY), instrument(SECOND_KEY))
        );
        store.checkpoints.put(
            "UPSTOX:" + MarketDataPipelineDataset.EQUITY_QUOTES,
            mapper.createObjectNode()
                .put("running", true)
                .put("cursor", FIRST_KEY)
                .put("checkpoint_updated_at", clock.instant().minusSeconds(30).toString())
        );
        FakeSource source = new FakeSource(mapper);
        source.failOnKey = SECOND_KEY;

        assertThatThrownBy(() -> service(source, store, 1).execute("market-quotes-sync"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic provider failure");

        assertThat(source.quoteFetchCount).containsEntry(FIRST_KEY, 1)
            .containsEntry(SECOND_KEY, 1);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("cursor").asText()).isEqualTo(FIRST_KEY);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("catalog_last_succeeded_at").asText())
            .isEqualTo(CATALOG_LAST_SUCCEEDED_AT.toString());
    }

    @Test
    void quoteResumeRestartsFromStartWhenCatalogFingerprintChanged() {
        Instant currentCatalogLastSucceededAt = CATALOG_LAST_SUCCEEDED_AT.plusSeconds(60);
        FakeStore store = new FakeStore(
            mapper,
            List.of(
                instrument(FIRST_KEY, currentCatalogLastSucceededAt),
                instrument(SECOND_KEY, currentCatalogLastSucceededAt)
            )
        );
        store.checkpoints.put(
            "UPSTOX:" + MarketDataPipelineDataset.EQUITY_QUOTES,
            mapper.createObjectNode()
                .put("running", true)
                .put("cursor", FIRST_KEY)
                .put("catalog_last_succeeded_at", CATALOG_LAST_SUCCEEDED_AT.toString())
                .put("checkpoint_updated_at", clock.instant().minusSeconds(30).toString())
        );
        FakeSource source = new FakeSource(mapper);
        source.failOnKey = SECOND_KEY;

        assertThatThrownBy(() -> service(source, store, 1).execute("market-quotes-sync"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic provider failure");

        assertThat(source.quoteFetchCount).containsEntry(FIRST_KEY, 1)
            .containsEntry(SECOND_KEY, 1);
        assertThat(store.checkpoint("UPSTOX", MarketDataPipelineDataset.EQUITY_QUOTES)
            .path("catalog_last_succeeded_at").asText())
            .isEqualTo(currentCatalogLastSucceededAt.toString());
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
        return service(source, store, batchSize, 5);
    }

    private MarketDataPipelineService service(
        FakeSource source,
        FakeStore store,
        int batchSize,
        int historyWriteBatchSize
    ) {
        return new MarketDataPipelineService(
            source,
            store,
            new MarketHoursService(new MarketTradingCalendarService(clock), clock),
            mapper,
            clock,
            batchSize,
            historyWriteBatchSize
        );
    }

    private MarketDataInstrument instrument(String key) {
        return instrument(key, CATALOG_LAST_SUCCEEDED_AT);
    }

    private List<String> canonicalNseKeys(int count) {
        return java.util.stream.IntStream.range(0, count)
            .mapToObj(index -> String.format(
                Locale.ROOT,
                "NSE_EQ|INE%09d",
                index + 1
            ))
            .toList();
    }

    private void seedQuoteCheckpoint(FakeStore store, String completedAt) {
        ObjectNode checkpoint = mapper.createObjectNode()
            .put("running", false)
            .put("completed_at", completedAt);
        store.saveCheckpoint(
            "UPSTOX",
            MarketDataPipelineDataset.EQUITY_QUOTES,
            "SUCCEEDED",
            checkpoint,
            completedAt,
            null
        );
    }

    private MarketDataInstrument instrument(String key, Instant catalogLastSucceededAt) {
        return new MarketDataInstrument(
            key,
            key.substring(key.indexOf('|') + 1),
            "NSE",
            "XNSE",
            "{}",
            "{}",
            "SUCCEEDED",
            "catalog-test-v1",
            catalogLastSucceededAt
        );
    }

    private MarketTradingCalendarSnapshot exchangeCalendar(
        MarketExchange exchange,
        Set<LocalDate> holidayDates
    ) {
        String sourceUrl = exchange == MarketExchange.NSE
            ? "https://www.nseindia.com/resources/exchange-communication-holidays"
            : "https://www.bseindia.com/markets/MarketInfo/DispNewNoticesCirculars.aspx";
        List<MarketTradingCalendarSnapshot.HolidayDeclaration> holidays =
            holidayDates.stream()
                .map(date -> new MarketTradingCalendarSnapshot.HolidayDeclaration(
                    date,
                    exchange,
                    MarketSegment.EQUITY_CASH,
                    sourceUrl,
                    LocalDate.parse("2026-01-01")
                ))
                .toList();
        return new MarketTradingCalendarSnapshot(
            exchange,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            holidays,
            List.of(),
            sourceUrl,
            LocalDate.parse("2026-01-01")
        );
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
        private final List<String> dailyHistoryV3Requests = new ArrayList<>();
        private final Map<String, List<JsonNode>> dailyHistoryV3ByKey =
            new LinkedHashMap<>();
        private final Set<String> emptyDailyHistoryV3Keys = new java.util.HashSet<>();
        private final Map<String, Integer> enrichmentFetchCount = new LinkedHashMap<>();
        private final Map<String, Set<String>> enrichmentFailures = new LinkedHashMap<>();
        private List<JsonNode> history = List.of();
        private CountDownLatch fetchStarted;
        private CountDownLatch releaseFetch;
        private String failOnKey;
        private String failHistoryOnKey;
        private String failDailyHistoryV3OnKey;
        private LocalDate lastHistoryFromDate;
        private LocalDate dailyHistoryV3FromDate;
        private LocalDate dailyHistoryV3ToDate;
        private boolean omitQuotes;
        private String omitQuoteKey;
        private boolean duplicateQuoteRecord;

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
        public void validateDailyHistoryV3Range(LocalDate fromDate, LocalDate toDate) {
            if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
                throw new IllegalArgumentException("Invalid V3 history date range.");
            }
        }

        @Override
        public String resolveDailyHistoryV3InstrumentKey(MarketDataInstrument instrument) {
            return instrument.instrumentKey();
        }

        @Override
        public List<MarketDataPipelineRecord> fetchDailyHistoryV3(
            List<MarketDataInstrument> instruments,
            LocalDate fromDate,
            LocalDate toDate
        ) {
            dailyHistoryV3FromDate = fromDate;
            dailyHistoryV3ToDate = toDate;
            MarketDataInstrument instrument = instruments.get(0);
            dailyHistoryV3Requests.add(instrument.instrumentKey());
            if (instrument.instrumentKey().equals(failDailyHistoryV3OnKey)) {
                throw new IllegalStateException("synthetic V3 request failure");
            }
            if (emptyDailyHistoryV3Keys.contains(instrument.instrumentKey())) {
                throw new NoHistoryAvailableException(instrument.instrumentKey(), List.of());
            }
            ArrayNode candles = mapper.createArrayNode();
            dailyHistoryV3ByKey.getOrDefault(instrument.instrumentKey(), List.of())
                .forEach(candles::add);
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

        @Override
        public List<MarketDataPipelineRecord> fetchDailyHistoryV3Once(
            List<MarketDataInstrument> instruments,
            LocalDate fromDate,
            LocalDate toDate
        ) {
            return fetchDailyHistoryV3(instruments, fromDate, toDate);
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
                if (duplicateQuoteRecord && !results.isEmpty()) {
                    results.add(results.get(0));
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
        private int historyAttestationInvalidations;
        private final List<String> upsertSources = new ArrayList<>();
        private final Map<MarketDataPipelineDataset, List<Integer>> upsertBatchSizes =
            new LinkedHashMap<>();
        private final List<String> historyCheckpointCursors = new ArrayList<>();
        private final List<String> noHistoryMarkers = new ArrayList<>();
        private final Map<String, Set<String>> freshEnrichment = new LinkedHashMap<>();
        private final Map<String, int[]> insufficientHistoryMarkers = new LinkedHashMap<>();
        private int yahooMappingMarkerClears;
        private int insufficientHistoryMarkerClears;
        private int canonicalSelectionCalls;
        private String lastHistoryReadSource;
        private RuntimeException historyUpsertFailure;
        private final Set<String> inactiveCanonicalKeys = new java.util.HashSet<>();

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
        public void clearInsufficientHistoryMarkers() {
            insufficientHistoryMarkerClears++;
            insufficientHistoryMarkers.entrySet().removeIf(entry -> {
                JsonNode history = histories.get(entry.getKey());
                return history != null
                    && history.isArray()
                    && history.size() >= 260
                    && history.size() >= entry.getValue()[0];
            });
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return instruments.stream()
                .filter(instrument -> instrument.instrumentKey().compareTo(cursor) > 0)
                .limit(limit)
                .toList();
        }

        @Override
        public List<MarketDataInstrument> loadCanonicalInstrumentsAfter(
            String cursor,
            int limit
        ) {
            return instruments.stream()
                .filter(instrument -> instrument.instrumentKey()
                    .matches("(NSE_EQ|BSE_EQ)\\|.+"))
                .filter(instrument -> instrument.instrumentKey().compareTo(cursor) > 0)
                .sorted(java.util.Comparator.comparing(MarketDataInstrument::instrumentKey))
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
        public List<MarketDataInstrument> loadActiveCanonicalInstrumentsByKeys(
            List<String> keys
        ) {
            canonicalSelectionCalls++;
            Set<String> requested = Set.copyOf(keys);
            return instruments.stream()
                .filter(instrument -> requested.contains(instrument.instrumentKey()))
                .filter(instrument -> instrument.instrumentKey()
                    .matches("(NSE_EQ|BSE_EQ)\\|.+"))
                .filter(instrument ->
                    !inactiveCanonicalKeys.contains(instrument.instrumentKey())
                )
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
        public String loadCheckpointStatus(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            JsonNode checkpoint = checkpoints.get(source + ":" + dataset);
            return checkpoint == null ? null : checkpoint.path("status").asText(null);
        }

        @Override
        public String loadCheckpointSourceVersion(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            JsonNode checkpoint = checkpoints.get(source + ":" + dataset);
            return checkpoint == null
                ? null
                : checkpoint.path("source_version").asText(null);
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            lastHistoryReadSource = source;
            Map<String, JsonNode> result = new LinkedHashMap<>();
            keys.forEach(key -> {
                if (histories.containsKey(key)) {
                    result.put(key, histories.get(key));
                }
            });
            return result;
        }

        @Override
        public HistorySourceSummary summarizeHistorySource(String source) {
            return new HistorySourceSummary(0, 0);
        }

        @Override
        public void invalidateHistoryAttestation() {
            historyAttestationInvalidations++;
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            if (dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                && historyUpsertFailure != null) {
                throw historyUpsertFailure;
            }
            upsertSources.add(source);
            upsertBatchSizes.computeIfAbsent(dataset, ignored -> new ArrayList<>())
                .add(records.size());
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
        public void markNoHistoryAvailable(String instrumentKey, int validBarCount) {
            noHistoryMarkers.add(instrumentKey);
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
            if (dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                && "RUNNING".equals(status)) {
                historyCheckpointCursors.add(value.path("cursor").asText());
            }
            checkpoints.put(source + ":" + dataset, value);
        }

        private JsonNode checkpoint(String source, MarketDataPipelineDataset dataset) {
            return checkpoints.get(source + ":" + dataset);
        }
    }
}
