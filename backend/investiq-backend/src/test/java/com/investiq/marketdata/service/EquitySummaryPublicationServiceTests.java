package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EquitySummaryPublicationServiceTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(
        Instant.parse("2026-01-06T12:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void publishesConsistentSnapshotAndSkipsAnUnchangedPublication() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        EquitySummaryPublicationService service = service(publicationStore, freshPipelineStore());

        assertThat(service.publish()).isEqualTo(1);
        String publishedHash = publicationStore.activeHash;
        assertThat(publishedHash).isNotBlank();
        assertThat(publicationStore.writtenRows).hasSize(1);
        assertThat(publicationStore.activatedPublication).isEqualTo(
            publicationStore.stagedPublication
        );
        assertThat(publicationStore.writtenRows.get(0).path("decision")
            .path("row_payload").path("features").path("rsi_14").asDouble()).isEqualTo(50);

        assertThat(service.publish()).isZero();
        assertThat(publicationStore.activeHash).isEqualTo(publishedHash);
        assertThat(publicationStore.writeCalls).isEqualTo(1);
    }

    @Test
    void failedPublicationValidationRetainsThePreviousActiveSnapshot() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        publicationStore.activeHash = "prior-valid-snapshot";
        publicationStore.valid = false;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore()).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("row-count validation");

        assertThat(publicationStore.activeHash).isEqualTo("prior-valid-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void publishesSyntheticUniversesAcrossTheFormerLimitAndFullUniverseSize()
        throws Exception {
        for (int expectedRows : List.of(2499, 2500, 2501, 2827, 2854)) {
            FakePublicationStore publicationStore =
                new FakePublicationStore(syntheticInputs(expectedRows));

            int publishedRows = service(
                publicationStore,
                freshPipelineStore(),
                10_000
            ).publish();

            assertThat(publishedRows).as("published count for %s inputs", expectedRows)
                .isEqualTo(expectedRows);
            assertThat(publicationStore.stagedTotalSymbols).isEqualTo(expectedRows);
            assertThat(publicationStore.expectedRows).isEqualTo(expectedRows);
            assertThat(publicationStore.writtenRows).hasSize(expectedRows);
            assertThat(publicationStore.activatedPublication)
                .isEqualTo(publicationStore.stagedPublication);
        }
    }

    @Test
    void publishesFreshIncompleteBseCatalogWithAnExplicitWarning() throws Exception {
        FakePublicationStore completeCatalogStore = new FakePublicationStore(input());
        assertThat(service(completeCatalogStore, freshPipelineStore()).publish()).isEqualTo(1);

        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore pipelineStore = freshPipelineStore();
        pipelineStore.catalogSourceVersion =
            "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";

        assertThat(service(publicationStore, pipelineStore).publish()).isEqualTo(1);
        assertThat(publicationStore.writtenRows.get(0).path("decision"))
            .isEqualTo(completeCatalogStore.writtenRows.get(0).path("decision"));
        assertThat(publicationStore.writtenRows.get(0).path("summary"))
            .isEqualTo(completeCatalogStore.writtenRows.get(0).path("summary"));
        assertThat(publicationStore.stagedPublication)
            .isNotEqualTo(completeCatalogStore.stagedPublication);
        assertThat(publicationStore.stagedStats.path("catalog_completeness").asText())
            .isEqualTo("DEGRADED_BSE");
        assertThat(publicationStore.stagedStats.path("catalog_source_version").asText())
            .isEqualTo("UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG");
        assertThat(publicationStore.stagedStats.path("warnings").get(0).asText())
            .contains("BSE catalog is incomplete")
            .contains("newly listed BSE instruments may be absent");
        assertThat(publicationStore.stagedStats.path("source_versions").path("history").asText())
            .isEqualTo("2026-01-06T11:30:00Z");
    }

    @Test
    void rejectsUnsupportedCatalogVersionsAndInputCoverageMismatch() throws Exception {
        FakePublicationStore unsupportedStore = new FakePublicationStore(input());
        FakePipelineStore unsupportedCatalog = freshPipelineStore();
        unsupportedCatalog.catalogSourceVersion = "BSE_CATALOG_WITHOUT_UPSTOX_FNO_MASTER";

        assertThatThrownBy(() -> service(unsupportedStore, unsupportedCatalog).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("catalog source version is unsupported");
        assertThat(unsupportedStore.loadCalls).isZero();
        assertThat(unsupportedStore.stagedPublication).isNull();

        FakePublicationStore incompleteCoverage = new FakePublicationStore(input());
        incompleteCoverage.inputCoverage = new EquityPublicationStore.InputCoverage(2, 0);
        assertThatThrownBy(() -> service(incompleteCoverage, freshPipelineStore()).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("input coverage changed");
        assertThat(incompleteCoverage.stagedPublication).isNull();
        assertThat(incompleteCoverage.activeHash).isNull();
    }

    @Test
    void degradedCatalogDoesNotBypassStaleHistoryOrQuoteRequirements() throws Exception {
        for (MarketDataPipelineDataset dataset : List.of(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            MarketDataPipelineDataset.EQUITY_QUOTES
        )) {
            FakePublicationStore publicationStore = new FakePublicationStore(input());
            publicationStore.activeHash = "prior-ready-snapshot";
            FakePipelineStore pipelineStore = freshPipelineStore();
            pipelineStore.catalogSourceVersion =
                "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG";
            pipelineStore.staleDataset = dataset;

            assertThatThrownBy(() -> service(publicationStore, pipelineStore).publish())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                    dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                        ? "history data is stale"
                        : "quotes data is stale"
                );
            assertThat(publicationStore.loadCalls).isZero();
            assertThat(publicationStore.stagedPublication).isNull();
            assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
            assertThat(publicationStore.activatedPublication).isNull();
        }
    }

    @Test
    void rejectsDuplicateInstrumentKeysBeforeStaging() throws Exception {
        JsonNode input = input();
        FakePublicationStore publicationStore = new FakePublicationStore(
            List.of(input, input.deepCopy())
        );
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("duplicate instrument key");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void rejectsUnresolvedDuplicateLogicalInstrumentsBeforeStaging() throws Exception {
        ObjectNode duplicate = (ObjectNode) input().deepCopy();
        duplicate.put("instrument_key", "NSE_EQ|INE0000000002");
        duplicate.put("mic", " xnse ");
        duplicate.put("ticker", " alpha ");
        FakePublicationStore publicationStore =
            new FakePublicationStore(List.of(input(), duplicate));
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("duplicate MIC+ticker identity");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void missingPersistedRecordCannotReplaceThePreviousReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore =
            new FakePublicationStore(syntheticInputs(2));
        publicationStore.activeHash = "prior-ready-snapshot";
        publicationStore.omitLastRecordOnWrite = true;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("row-count validation");

        assertThat(publicationStore.expectedRows).isEqualTo(2);
        assertThat(publicationStore.writtenRows).hasSize(1);
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void midBatchPersistenceFailureRetainsThePreviousReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore =
            new FakePublicationStore(syntheticInputs(40));
        publicationStore.activeHash = "prior-ready-snapshot";
        publicationStore.failDuringWrite = true;

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("synthetic mid-batch persistence failure");

        assertThat(publicationStore.writtenRows).isNotEmpty().hasSizeLessThan(40);
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void rejectsMissingInstrumentKeyWithoutPublishing() throws Exception {
        ObjectNode missingKey = (ObjectNode) input().deepCopy();
        missingKey.remove("instrument_key");
        FakePublicationStore publicationStore = new FakePublicationStore(missingKey);
        publicationStore.activeHash = "prior-ready-snapshot";

        assertThatThrownBy(() -> service(publicationStore, freshPipelineStore(), 10_000)
            .publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("missing an instrument key");

        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
    }

    @Test
    void staleUpstreamCheckpointBlocksPublicationBeforeReadingTheUniverse() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore stale = new FakePipelineStore(
            Instant.parse("2025-12-01T00:00:00Z")
        );

        assertThatThrownBy(() -> service(publicationStore, stale).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("catalog data is stale");

        assertThat(publicationStore.loadCalls).isZero();
    }

    @Test
    void staleQuoteCheckpointBlocksIntradayPublication() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore staleQuotes = freshPipelineStore();
        staleQuotes.staleDataset = MarketDataPipelineDataset.EQUITY_QUOTES;

        assertThatThrownBy(() -> service(publicationStore, staleQuotes).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quotes data is stale");

        assertThat(publicationStore.loadCalls).isZero();
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void runningQuoteCheckpointBlocksBeforeReadingInputsAndPreservesReadyPublication()
        throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        publicationStore.activeHash = "prior-ready-snapshot";
        FakePipelineStore runningQuotes = freshPipelineStore();
        runningQuotes.runningDataset = MarketDataPipelineDataset.EQUITY_QUOTES;

        assertThatThrownBy(() -> service(publicationStore, runningQuotes).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("quotes has no completed sync");

        assertThat(publicationStore.loadCalls).isZero();
        assertThat(publicationStore.stagedPublication).isNull();
        assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
        assertThat(publicationStore.activatedPublication).isNull();
    }

    @Test
    void staleHistoryOrFundamentalsBlockPublicationAndRetainTheActiveSnapshot()
        throws Exception {
        for (MarketDataPipelineDataset dataset : List.of(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS
        )) {
            FakePublicationStore publicationStore = new FakePublicationStore(input());
            publicationStore.activeHash = "prior-ready-snapshot";
            FakePipelineStore stalePipeline = freshPipelineStore();
            stalePipeline.staleDataset = dataset;

            assertThatThrownBy(() -> service(publicationStore, stalePipeline).publish())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                    dataset == MarketDataPipelineDataset.EQUITY_HISTORY
                        ? "history data is stale"
                        : "fundamentals data is stale"
                );

            assertThat(publicationStore.loadCalls).isZero();
            assertThat(publicationStore.activeHash).isEqualTo("prior-ready-snapshot");
            assertThat(publicationStore.activatedPublication).isNull();
        }
    }

    @Test
    void refusesToActivateWhenAnUpstreamDatasetChangesDuringCalculation() throws Exception {
        FakePublicationStore publicationStore = new FakePublicationStore(input());
        FakePipelineStore pipelineStore = freshPipelineStore();
        pipelineStore.changeAfterInitialChecks = true;

        assertThatThrownBy(() -> service(publicationStore, pipelineStore).publish())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("changed during snapshot calculation");

        assertThat(publicationStore.activatedPublication).isNull();
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore
    ) {
        return service(publicationStore, pipelineStore, 100);
    }

    private EquitySummaryPublicationService service(
        FakePublicationStore publicationStore,
        MarketDataPipelineStore pipelineStore,
        int maxUniverseSize
    ) {
        return new EquitySummaryPublicationService(
            publicationStore,
            pipelineStore,
            new TechnicalIndicatorCalculator(),
            mapper,
            clock,
            "NSE_BSE_EQUITIES",
            maxUniverseSize
        );
    }

    private FakePipelineStore freshPipelineStore() {
        return new FakePipelineStore(Instant.parse("2026-01-06T11:30:00Z"));
    }

    private JsonNode input() throws Exception {
        ObjectNode record = mapper.createObjectNode();
        record.put("instrument_key", "XNSE|ISIN:INE0000000001");
        record.put("ticker", "ALPHA");
        record.put("exchange", "NSE");
        record.put("mic", "XNSE");
        record.put("segment", "NSE_EQ");
        record.put("instrument_type", "EQ");
        record.put("quote_timestamp", "2026-01-05T12:00:00+05:30");
        record.put("instrument_json", "{\"sector\":\"Technology\"}");
        record.put("quote_json", """
            {"last_price":"100","volume":"100000","average_price":"100",
             "timestamp":"2026-01-05T12:00:00+05:30",
             "ohlc":{"open":"100","high":"100","low":"100","close":"100"},
             "depth":{"buy":[{"price":"99.9"}],"sell":[{"price":"100.1"}]}}
            """);
        record.put("history_json", historyJson());
        record.put("fundamentals_json", "{}");
        record.put("yahoo_enrichment_json", (String) null);
        record.put("options_enrichment_json", (String) null);
        return record;
    }

    private List<JsonNode> syntheticInputs(int count) throws Exception {
        JsonNode template = input();
        List<JsonNode> inputs = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            ObjectNode record = (ObjectNode) template.deepCopy();
            record.put("instrument_key", String.format(
                java.util.Locale.ROOT,
                "XNSE|ISIN:INE%010d",
                index + 1
            ));
            record.put("ticker", String.format(java.util.Locale.ROOT, "SYN%05d", index + 1));
            record.put("history_json", "[]");
            inputs.add(record);
        }
        return inputs;
    }

    private String historyJson() throws Exception {
        var candles = mapper.createArrayNode();
        LocalDate first = LocalDate.parse("2025-10-01");
        for (int index = 0; index < 50; index++) {
            candles.add(mapper.createObjectNode()
                .put("trade_date", first.plusDays(index).toString())
                .put("open", "100")
                .put("high", "100")
                .put("low", "100")
                .put("close", "100")
                .put("volume", "100000"));
        }
        return mapper.writeValueAsString(candles);
    }

    private final class FakePublicationStore implements EquityPublicationStore {
        private final List<JsonNode> inputs;
        private final List<JsonNode> writtenRows = new ArrayList<>();
        private String activeHash;
        private String stagedHash;
        private String stagedPublication;
        private String activatedPublication;
        private JsonNode stagedStats;
        private EquityPublicationStore.InputCoverage inputCoverage;
        private int stagedTotalSymbols = -1;
        private int expectedRows = -1;
        private int writeCalls;
        private int loadCalls;
        private boolean valid = true;
        private boolean omitLastRecordOnWrite;
        private boolean failDuringWrite;

        private FakePublicationStore(JsonNode input) {
            this(List.of(input));
        }

        private FakePublicationStore(List<JsonNode> inputs) {
            List<JsonNode> copiedInputs = new ArrayList<>(inputs.size());
            for (JsonNode input : inputs) {
                copiedInputs.add(input.deepCopy());
            }
            copiedInputs.sort(Comparator.comparing(this::instrumentKey));
            this.inputs = List.copyOf(copiedInputs);
            this.inputCoverage = new EquityPublicationStore.InputCoverage(inputs.size(), 0);
        }

        @Override
        public EquityPublicationStore.InputCoverage loadInputCoverage() {
            return inputCoverage;
        }

        @Override
        public List<JsonNode> loadInputsAfter(String cursor, int limit) {
            loadCalls++;
            List<JsonNode> page = new ArrayList<>();
            for (JsonNode input : inputs) {
                if (!cursor.isEmpty() && instrumentKey(input).compareTo(cursor) <= 0) {
                    continue;
                }
                page.add(input.deepCopy());
                if (page.size() == limit) {
                    break;
                }
            }
            return List.copyOf(page);
        }

        @Override
        public JsonNode loadMarketRegime() {
            return mapper.createObjectNode()
                .put("close", 100.0)
                .put("dma_200", 90.0);
        }

        @Override
        public String activeContentHash(String universeKey) {
            return activeHash;
        }

        @Override
        public void createStagingPublication(
            String universeKey,
            String publicationId,
            int totalSymbols,
            String contentHash,
            JsonNode stats
        ) {
            stagedPublication = publicationId;
            stagedHash = contentHash;
            stagedTotalSymbols = totalSymbols;
            stagedStats = stats.deepCopy();
        }

        @Override
        public void writeRows(String universeKey, String publicationId, List<JsonNode> rows) {
            writeCalls++;
            writtenRows.clear();
            int rowsToPersist = failDuringWrite
                ? rows.size() / 2
                : omitLastRecordOnWrite ? Math.max(0, rows.size() - 1) : rows.size();
            for (int index = 0; index < rowsToPersist; index++) {
                writtenRows.add(rows.get(index).deepCopy());
            }
            if (failDuringWrite) {
                throw new IllegalStateException("synthetic mid-batch persistence failure");
            }
        }

        @Override
        public boolean validate(String universeKey, String publicationId, int expectedRows) {
            this.expectedRows = expectedRows;
            return valid && writtenRows.size() == expectedRows;
        }

        @Override
        public void activate(
            String universeKey,
            String publicationId,
            String leaseKey,
            String leaseOwner
        ) {
            activatedPublication = publicationId;
            activeHash = stagedHash;
        }

        @Override
        public void rollback(
            String universeKey,
            String publicationId,
            String leaseKey,
            String leaseOwner
        ) {
            activatedPublication = publicationId;
        }

        private String instrumentKey(JsonNode row) {
            return row.path("instrument_key").asText("");
        }
    }

    private static final class FakePipelineStore implements MarketDataPipelineStore {
        private final Instant completedAt;
        private int checkpointReads;
        private String catalogSourceVersion = "UPSTOX_NSE_FO_MASTER_V1";
        private boolean changeAfterInitialChecks;
        private MarketDataPipelineDataset staleDataset;
        private MarketDataPipelineDataset runningDataset;

        private FakePipelineStore(Instant completedAt) {
            this.completedAt = completedAt;
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return List.of();
        }

        @Override
        public JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset) {
            ObjectNode checkpoint = new ObjectMapper().createObjectNode();
            boolean running = dataset == runningDataset;
            checkpoint.put("running", running);
            checkpointReads++;
            Duration staleBy = switch (dataset) {
                case EQUITY_HISTORY -> Duration.ofDays(2);
                case EQUITY_FUNDAMENTALS -> Duration.ofDays(8);
                default -> Duration.ofHours(2);
            };
            Instant value = staleDataset == dataset
                ? completedAt.minus(staleBy)
                : completedAt;
            value = changeAfterInitialChecks && checkpointReads > 4
                ? completedAt.plusSeconds(60)
                : value;
            if (!running) {
                checkpoint.put("completed_at", value.toString());
            }
            return checkpoint;
        }

        @Override
        public String loadCheckpointSourceVersion(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            return catalogSourceVersion;
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            return Map.of();
        }

        @Override
        public HistorySourceSummary summarizeHistorySource(String source) {
            return new HistorySourceSummary(0, 0);
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            throw new UnsupportedOperationException();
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
            throw new UnsupportedOperationException();
        }
    }
}
