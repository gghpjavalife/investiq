package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LegacyInstrumentHistoryReconcilerTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(
        Instant.parse("2026-12-25T07:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void copiesOnlyNonConflictingLegacyOnlyCandlesAndIsIdempotent() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        ArrayNode legacy = candles(
            candle("2026-01-02", "10.00"),
            candle("2026-01-03", "11.00")
        );
        ArrayNode canonical = candles(
            candle("2026-01-03", "11.0"),
            candle("2026-01-04", "12.00")
        );
        store.put(LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE, legacyKey, legacy);
        store.put("UPSTOX", canonicalKey, canonical);

        LegacyInstrumentHistoryReconciler reconciler = reconciler(store);
        var first = reconciler.reconcile();

        assertThat(first.verifiedMappings()).isEqualTo(1);
        assertThat(first.mappingsWithHistory()).isEqualTo(1);
        assertThat(first.reconciledCandleCount()).isEqualTo(1);
        assertThat(first.rowsWritten()).isEqualTo(1);
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.RECONCILED_HISTORY_SOURCE,
            canonicalKey
        )).isEqualTo(candles(candle("2026-01-02", "10.00")));
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE,
            legacyKey
        )).isEqualTo(legacy);
        assertThat(store.history("UPSTOX", canonicalKey)).isEqualTo(canonical);

        var second = reconciler.reconcile();

        assertThat(second.updatedMappings()).isZero();
        assertThat(second.rowsWritten()).isZero();
        assertThat(store.writeCalls).isEqualTo(1);
    }

    @Test
    void preflightCountsMissingHistoryWithoutWritingOrChangingSourceRows() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        ArrayNode legacy = candles(
            candle("2026-01-02", "10.00"),
            candle("2026-01-03", "11.00")
        );
        ArrayNode canonical = candles(candle("2026-01-03", "11.0"));
        store.put(LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE, legacyKey, legacy);
        store.put("UPSTOX", canonicalKey, canonical);
        store.put(
            LegacyInstrumentHistoryReconciler.RECONCILED_HISTORY_SOURCE,
            "NSE_EQ|INE000SYN0099",
            candles(candle("2026-01-01", "9.00"), candle("2026-01-04", "12.00"))
        );

        var result = reconciler(store).preflight();

        assertThat(result.verifiedMappingCount()).isEqualTo(1);
        assertThat(result.mappingsWithLegacyHistory()).isEqualTo(1);
        assertThat(result.legacyOnlyCandleCount()).isEqualTo(1);
        assertThat(result.additionalCandleCount()).isEqualTo(1);
        assertThat(result.reconciliationOwnedRecordCount()).isEqualTo(1);
        assertThat(result.reconciliationOwnedCandleCount()).isEqualTo(2);
        assertThat(result.conflicts()).isEmpty();
        assertThat(result.inputFingerprint()).isNotBlank();
        assertThat(store.writeCalls).isZero();
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE,
            legacyKey
        )).isEqualTo(legacy);
        assertThat(store.history("UPSTOX", canonicalKey)).isEqualTo(canonical);
    }

    @Test
    void refusesToRunWhileAConflictingExecutionIsStillRunning() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        InMemoryJobExecutionRepository executions = new DurableInMemoryJobExecutionRepository();
        executions.save(new JobExecution(
            "orphaned-quote-execution",
            "market-quotes-sync",
            "quotes-1",
            JobExecutionState.RUNNING,
            1,
            3,
            clock.instant().minusSeconds(3_600),
            null,
            null
        ));
        LegacyInstrumentHistoryReconciler reconciler = reconciler(store, executions);

        assertThatThrownBy(reconciler::reconcile)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("market-quotes-sync")
            .hasMessageContaining("orphaned-quote-execution");
        assertThatThrownBy(reconciler::reverse)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("market-quotes-sync");
        assertThat(store.historyLoads).isZero();
        assertThat(store.writeCalls).isZero();
    }

    @Test
    void refusesToRunWithoutCrossProcessLeaseSupport() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        LegacyInstrumentHistoryReconciler reconciler = reconciler(
            store,
            new InMemoryJobExecutionRepository()
        );

        assertThatThrownBy(reconciler::reconcile)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("durable cross-process job leases");
        assertThat(store.historyLoads).isZero();
        assertThat(store.writeCalls).isZero();
    }

    @Test
    void releasesAcquiredJobLeasesWhenAConflictingSharedLeaseIsHeld() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        InMemoryJobExecutionRepository executions = new DurableInMemoryJobExecutionRepository();
        String sharedLease = MarketDataPipelineService.SHARED_ENRICHMENT_LEASE;
        assertThat(executions.tryAcquire(sharedLease, "existing-stage3-owner")).isTrue();
        LegacyInstrumentHistoryReconciler reconciler = reconciler(store, executions);

        assertThatThrownBy(reconciler::reconcile)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(sharedLease);

        assertThat(executions.tryAcquire("equity-fundamentals-sync", "probe-owner"))
            .isTrue();
        executions.release("equity-fundamentals-sync", "probe-owner");
        executions.release(sharedLease, "existing-stage3-owner");
        assertThat(store.historyLoads).isZero();
        assertThat(store.writeCalls).isZero();
    }

    @Test
    void refusesToReconcileConflictingOverlappingCandles() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        store.put(
            LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE,
            legacyKey,
            candles(candle("2026-01-02", "10.00"))
        );
        store.put(
            "UPSTOX",
            canonicalKey,
            candles(candle("2026-01-02", "10.50"))
        );

        assertThatThrownBy(() ->
            reconciler(store).reconcile()
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Historical OHLCV conflicts");
        assertThat(store.writeCalls).isZero();
    }

    @Test
    void reversesWithoutChangingEitherOriginalHistorySource() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);
        InMemoryStore store = new InMemoryStore(List.of(mapping(legacyKey, canonicalKey)));
        ArrayNode legacy = candles(candle("2026-01-02", "10.00"));
        ArrayNode canonical = candles(candle("2026-01-03", "11.00"));
        store.put(LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE, legacyKey, legacy);
        store.put("UPSTOX", canonicalKey, canonical);
        LegacyInstrumentHistoryReconciler reconciler = reconciler(store);

        reconciler.reconcile();
        var reversed = reconciler.reverse();

        assertThat(reversed.updatedMappings()).isEqualTo(1);
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.RECONCILED_HISTORY_SOURCE,
            canonicalKey
        )).isEqualTo(mapper.createArrayNode());
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.LEGACY_HISTORY_SOURCE,
            legacyKey
        )).isEqualTo(legacy);
        assertThat(store.history("UPSTOX", canonicalKey)).isEqualTo(canonical);

        reconciler.reconcile();
        assertThat(store.history(
            LegacyInstrumentHistoryReconciler.RECONCILED_HISTORY_SOURCE,
            canonicalKey
        )).isEqualTo(legacy);
    }

    @Test
    void rejectsAmbiguousMappingsBeforeAnyHistoryWrite() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        InMemoryStore store = new InMemoryStore(List.of(
            mapping(legacyKey(canonicalKey), canonicalKey),
            mapping(legacyKeyWithPadding(canonicalKey), canonicalKey)
        ));

        assertThatThrownBy(() ->
            reconciler(store).reconcile()
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("not one-to-one");
        assertThat(store.writeCalls).isZero();
    }

    private LegacyInstrumentIdentityMapping mapping(String legacyKey, String canonicalKey) {
        String providerIds = "{\"legacy_gghp\":\"" + canonicalKey + "\"}";
        return LegacyInstrumentIdentityMapping.verified(
            mapper,
            legacyKey,
            "LEGACY_GGHP",
            "SYNTHETIC",
            "NSE",
            "XNSE",
            "SYNTHETIC",
            "INE000SYN0001",
            providerIds,
            canonicalKey,
            "UPSTOX",
            "SYNTHETIC",
            "NSE",
            "XNSE",
            "SYNTHETIC",
            "INE000SYN0001"
        ).orElseThrow();
    }

    private LegacyInstrumentHistoryReconciler reconciler(InMemoryStore store) {
        return reconciler(store, new DurableInMemoryJobExecutionRepository());
    }

    private LegacyInstrumentHistoryReconciler reconciler(
        InMemoryStore store,
        InMemoryJobExecutionRepository executions
    ) {
        return new LegacyInstrumentHistoryReconciler(
            store,
            mapper,
            clock,
            executions,
            "ALL_NSE_BSE"
        );
    }

    private String legacyKey(String canonicalKey) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
            canonicalKey.getBytes(StandardCharsets.UTF_8)
        );
        return "XNSE|LEGACY_GGHP:" + encoded;
    }

    private String legacyKeyWithPadding(String canonicalKey) {
        String encoded = Base64.getUrlEncoder().encodeToString(
            canonicalKey.getBytes(StandardCharsets.UTF_8)
        );
        return "XNSE|LEGACY_GGHP:" + encoded;
    }

    private ArrayNode candles(ObjectNode... values) {
        ArrayNode result = mapper.createArrayNode();
        for (ObjectNode value : values) {
            result.add(value);
        }
        return result;
    }

    private ObjectNode candle(String date, String close) {
        return mapper.createObjectNode()
            .put("trade_date", date)
            .put("open", close)
            .put("high", close)
            .put("low", close)
            .put("close", close)
            .put("volume", "100");
    }

    private static final class DurableInMemoryJobExecutionRepository
        extends InMemoryJobExecutionRepository {
        @Override
        public boolean supportsCrossProcessLeases() {
            return true;
        }
    }

    private static final class InMemoryStore implements MarketDataPipelineStore {
        private final List<LegacyInstrumentIdentityMapping> mappings;
        private final Map<String, Map<String, JsonNode>> histories = new HashMap<>();
        private int historyLoads;
        private int writeCalls;

        private InMemoryStore(List<LegacyInstrumentIdentityMapping> mappings) {
            this.mappings = mappings;
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return List.of();
        }

        @Override
        public List<LegacyInstrumentIdentityMapping> loadVerifiedLegacyInstrumentMappings() {
            return mappings;
        }

        @Override
        public JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset) {
            return null;
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            historyLoads++;
            Map<String, JsonNode> sourceHistories = histories.getOrDefault(source, Map.of());
            Map<String, JsonNode> result = new HashMap<>();
            for (String key : keys) {
                if (sourceHistories.containsKey(key)) {
                    result.put(key, sourceHistories.get(key).deepCopy());
                }
            }
            return result;
        }

        @Override
        public HistorySourceSummary summarizeHistorySource(String source) {
            Map<String, JsonNode> sourceHistories = histories.getOrDefault(source, Map.of());
            return new HistorySourceSummary(
                sourceHistories.size(),
                sourceHistories.values().stream().mapToInt(JsonNode::size).sum()
            );
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            assertThat(dataset).isEqualTo(MarketDataPipelineDataset.EQUITY_HISTORY);
            writeCalls++;
            Map<String, JsonNode> sourceHistories =
                histories.computeIfAbsent(source, ignored -> new HashMap<>());
            for (MarketDataPipelineRecord record : records) {
                sourceHistories.put(record.instrumentKey(), record.payload().deepCopy());
            }
            return records.size();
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
        }

        private void put(String source, String key, JsonNode history) {
            histories.computeIfAbsent(source, ignored -> new HashMap<>())
                .put(key, history.deepCopy());
        }

        private JsonNode history(String source, String key) {
            return histories.getOrDefault(source, Map.of()).get(key);
        }
    }
}
