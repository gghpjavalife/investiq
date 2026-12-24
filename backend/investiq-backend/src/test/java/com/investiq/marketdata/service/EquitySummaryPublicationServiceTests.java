package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
        return new EquitySummaryPublicationService(
            publicationStore,
            pipelineStore,
            new TechnicalIndicatorCalculator(),
            mapper,
            clock,
            "NSE_BSE_EQUITIES",
            100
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
        private final JsonNode input;
        private final List<JsonNode> writtenRows = new ArrayList<>();
        private String activeHash;
        private String stagedHash;
        private String stagedPublication;
        private String activatedPublication;
        private int writeCalls;
        private int loadCalls;
        private boolean valid = true;

        private FakePublicationStore(JsonNode input) {
            this.input = input;
        }

        @Override
        public List<JsonNode> loadInputsAfter(String cursor, int limit) {
            loadCalls++;
            return cursor.isEmpty() ? List.of(input.deepCopy()) : List.of();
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
        }

        @Override
        public void writeRows(String universeKey, String publicationId, List<JsonNode> rows) {
            writeCalls++;
            writtenRows.clear();
            rows.forEach(row -> writtenRows.add(row.deepCopy()));
        }

        @Override
        public boolean validate(String universeKey, String publicationId, int expectedRows) {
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
    }

    private static final class FakePipelineStore implements MarketDataPipelineStore {
        private final Instant completedAt;
        private int checkpointReads;
        private boolean changeAfterInitialChecks;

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
            checkpoint.put("running", false);
            checkpointReads++;
            Instant value = changeAfterInitialChecks && checkpointReads > 4
                ? completedAt.plusSeconds(60)
                : completedAt;
            checkpoint.put("completed_at", value.toString());
            return checkpoint;
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            return Map.of();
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
