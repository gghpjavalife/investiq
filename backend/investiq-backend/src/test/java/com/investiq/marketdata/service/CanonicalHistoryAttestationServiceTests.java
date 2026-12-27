package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.service.MarketDataPipelineStore.HistoryRecord;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CanonicalHistoryAttestationServiceTests {
    private static final String CATALOG_SOURCE = "UPSTOX+BSE";
    private static final String CATALOG_VERSION = "UPSTOX_NSE_FO_MASTER_V1";
    private static final String INSTRUMENT_A = "NSE_EQ|INE0000000001";
    private static final String INSTRUMENT_B = "NSE_EQ|INE0000000002";
    private static final Instant NOW = Instant.parse("2026-01-06T12:00:00Z");

    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void attestsCompleteCanonicalHistoryAndPersistsItsFingerprint() throws Exception {
        FakeStore store = freshStore();

        CanonicalHistoryAttestationService.Attestation result = service(store).attest();

        assertThat(result.expectedInstrumentCount()).isEqualTo(1);
        assertThat(result.validatedInstrumentCount()).isEqualTo(1);
        assertThat(result.exemptInstrumentCount()).isZero();
        assertThat(result.latestValidatedTradingDate()).isEqualTo("2026-01-06");
        assertThat(result.fingerprint()).matches("[0-9a-f]{64}");
        assertThat(store.status(MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE))
            .isEqualTo("SUCCEEDED");
        assertThat(store.checkpoint(MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE)
            .path("history_fingerprint").asText()).isEqualTo(result.fingerprint());
    }

    @Test
    void acceptsValidCanonicalCandlesWithLegacyStoredContentHashFormat()
        throws Exception {
        FakeStore store = freshStore();
        HistoryRecord legacyHashRecord = store.histories.get(INSTRUMENT_A);
        store.histories.put(INSTRUMENT_A, new HistoryRecord(
            legacyHashRecord.instrumentKey(),
            legacyHashRecord.candles(),
            legacyHashRecord.barCount(),
            "legacy-migration-source-row-hash",
            legacyHashRecord.sourceVersion(),
            legacyHashRecord.lastSyncedDate()
        ));

        CanonicalHistoryAttestationService.Attestation result = service(store).attest();

        assertThat(result.validatedInstrumentCount()).isEqualTo(1);
        assertThat(result.exemptInstrumentCount()).isZero();
        assertThat(result.fingerprint()).matches("[0-9a-f]{64}");
        assertThat(store.checkpoint(MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE)
            .path("history_fingerprint").asText()).isEqualTo(result.fingerprint());
    }

    @Test
    void attestsValidCanonicalHistoryBelowTheFormerTwoHundredSixtyBarGate()
        throws Exception {
        FakeStore store = freshStore();
        store.addHistory(INSTRUMENT_A, validCandles(50));

        CanonicalHistoryAttestationService.Attestation result = service(store).attest();

        assertThat(result.validatedInstrumentCount()).isEqualTo(1);
        assertThat(result.exemptInstrumentCount()).isZero();
        assertThat(result.freshnessStatus()).isEqualTo("FRESH");
        assertThat(result.missingRequiredTradingDateCount()).isZero();
    }

    @Test
    void rejectsMissingCanonicalHistoryAndIncompleteInstrumentCoverage() throws Exception {
        FakeStore store = freshStore();
        store.instruments.add(instrument(INSTRUMENT_B, "{}"));

        assertThatThrownBy(() -> service(store).attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("missing for a required active instrument");
    }

    @Test
    void rejectsInvalidOhlcvAndDuplicateTradeDates() throws Exception {
        FakeStore invalidOhlc = freshStore();
        JsonNode candles = validCandles();
        ((ObjectNode) candles.get(0)).put("high", "0");
        invalidOhlc.addHistory(INSTRUMENT_A, candles);
        assertThatThrownBy(() -> service(invalidOhlc).attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("invalid OHLCV");

        FakeStore duplicateDates = freshStore();
        JsonNode duplicate = validCandles();
        ((ObjectNode) duplicate.get(1)).put(
            "trade_date",
            duplicate.get(0).path("trade_date").asText()
        );
        duplicateDates.addHistory(INSTRUMENT_A, duplicate);
        assertThatThrownBy(() -> service(duplicateDates).attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("duplicate candle trade dates");
    }

    @Test
    void degradesHistoryThatDoesNotCoverTheLatestCompletedTradingDate() throws Exception {
        FakeStore store = freshStore();
        JsonNode candles = validCandles();
        for (JsonNode candle : candles) {
            LocalDate priorDate = LocalDate.parse(candle.path("trade_date").asText())
                .minusDays(1);
            ((ObjectNode) candle).put("trade_date", priorDate.toString());
        }
        store.addHistory(INSTRUMENT_A, candles);

        CanonicalHistoryAttestationService.Attestation result = service(store).attest();

        assertThat(result.freshnessStatus()).isEqualTo("DEGRADED");
        assertThat(result.missingRequiredTradingDateCount()).isEqualTo(1);
        assertThat(store.checkpoint(MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE)
            .path("freshness_status").asText()).isEqualTo("DEGRADED");
    }

    @Test
    void insufficientHistoryMarkerDoesNotHideAStaleShortHistory() throws Exception {
        FakeStore store = freshStore();
        JsonNode candles = validCandles(50);
        for (JsonNode candle : candles) {
            LocalDate priorDate = LocalDate.parse(candle.path("trade_date").asText())
                .minusDays(1);
            ((ObjectNode) candle).put("trade_date", priorDate.toString());
        }
        store.instruments.set(0, instrument(
            INSTRUMENT_A,
            "{\"history_status\":{\"status\":\"INSUFFICIENT_HISTORY\","
                + "\"valid_bar_count\":50,\"required_bar_count\":260}}"
        ));
        store.addHistory(INSTRUMENT_A, candles);

        CanonicalHistoryAttestationService.Attestation result = service(store).attest();

        assertThat(result.validatedInstrumentCount()).isEqualTo(1);
        assertThat(result.exemptInstrumentCount()).isZero();
        assertThat(result.freshnessStatus()).isEqualTo("DEGRADED");
        assertThat(result.missingRequiredTradingDateCount()).isEqualTo(1);
    }

    @Test
    void insufficientHistoryMarkerCannotReplaceThePersistedHistoryRow() throws Exception {
        FakeStore store = new FakeStore();
        store.instruments.add(instrument(
            INSTRUMENT_A,
            "{\"history_status\":{\"status\":\"INSUFFICIENT_HISTORY\","
                + "\"valid_bar_count\":0,\"required_bar_count\":260}}"
        ));

        assertThatThrownBy(() -> service(store).attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("missing for a required active instrument");
    }

    @Test
    void failsClosedWhenConfiguredCalendarDoesNotCoverTheCurrentTradingDate()
        throws Exception {
        FakeStore store = freshStore();

        assertThatThrownBy(() -> service(store, LocalDate.parse("2025-12-31")).attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("calendar does not cover");
    }

    @Test
    void refusesToAttestWhileCatalogRefreshLeaseIsActive() throws Exception {
        FakeStore store = freshStore();
        InMemoryJobExecutionRepository executions = new InMemoryJobExecutionRepository();
        assertThat(executions.tryAcquire("instrument-catalog-sync", "catalog-owner"))
            .isTrue();

        assertThatThrownBy(() -> service(store, LocalDate.parse("2026-12-31"), executions)
            .attest())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("instrument catalog is changing");
        assertThat(store.status(MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE)).isNull();
    }

    @Test
    void acceptsExplicitNoHistoryExemptionButBindsAttestationToCatalogVersion()
        throws Exception {
        FakeStore store = freshStore();
        store.instruments.clear();
        store.instruments.add(instrument(
            INSTRUMENT_A,
            "{\"history_status\":{\"status\":\"NO_HISTORY_AVAILABLE\"}}"
        ));
        CanonicalHistoryAttestationService attestationService = service(store);

        CanonicalHistoryAttestationService.Attestation result =
            attestationService.attest();

        assertThat(result.exemptInstrumentCount()).isEqualTo(1);
        assertThat(result.validatedInstrumentCount()).isZero();
        assertThatThrownBy(() -> attestationService.requireFresh(
            "2026-01-06T11:30:00Z",
            "DIFFERENT_CATALOG_VERSION"
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("does not match the current source version");

        store.attestationSourceVersion = "0".repeat(64);
        assertThatThrownBy(() -> attestationService.requireFresh(
            "2026-01-06T11:30:00Z",
            CATALOG_VERSION
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("does not match the current source version");
    }

    @Test
    void acceptsStaleSuccessfulAttestationWhenElapsedFreshnessIsDisabled() throws Exception {
        FakeStore store = freshStore();
        CanonicalHistoryAttestationService attestationService = service(
            store,
            LocalDate.parse("2026-12-31"),
            new InMemoryJobExecutionRepository(),
            false
        );
        CanonicalHistoryAttestationService.Attestation attestation =
            attestationService.attest();
        ObjectNode checkpoint = (ObjectNode) store.checkpoint(
            MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE
        );
        String oldTimestamp = NOW.minus(Duration.ofDays(3)).toString();
        checkpoint.put("validated_at", oldTimestamp);
        checkpoint.put("completed_at", oldTimestamp);

        assertThat(attestationService.requireFresh(
            "2026-01-06T11:30:00Z",
            CATALOG_VERSION
        ).fingerprint()).isEqualTo(attestation.fingerprint());
    }

    private FakeStore freshStore() throws Exception {
        FakeStore store = new FakeStore();
        store.instruments.add(instrument(INSTRUMENT_A, "{}"));
        store.addHistory(INSTRUMENT_A, validCandles());
        return store;
    }

    private CanonicalHistoryAttestationService service(FakeStore store) {
        return service(store, LocalDate.parse("2026-12-31"));
    }

    private CanonicalHistoryAttestationService service(
        FakeStore store,
        LocalDate validThrough
    ) {
        return service(store, validThrough, new InMemoryJobExecutionRepository());
    }

    private CanonicalHistoryAttestationService service(
        FakeStore store,
        LocalDate validThrough,
        InMemoryJobExecutionRepository executionRepository
    ) {
        return service(store, validThrough, executionRepository, true);
    }

    private CanonicalHistoryAttestationService service(
        FakeStore store,
        LocalDate validThrough,
        InMemoryJobExecutionRepository executionRepository,
        boolean enforceFreshness
    ) {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(clock);
        calendar.refresh(List.of(new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2025-01-01"),
            validThrough,
            Set.of(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY
            ),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(),
            List.of(),
            "https://www.nseindia.com/market-data/holidays",
            LocalDate.parse("2026-01-06")
        )));
        return new CanonicalHistoryAttestationService(
            store,
            new MarketHoursService(calendar, clock),
            mapper,
            clock,
            executionRepository,
            enforceFreshness
        );
    }

    private MarketDataInstrument instrument(String key, String payload) {
        return new MarketDataInstrument(
            key,
            key.endsWith("1") ? "ALPHA" : "BETA",
            "NSE",
            "XNSE",
            payload,
            "{}"
        );
    }

    private JsonNode validCandles() {
        return validCandles(260);
    }

    private JsonNode validCandles(int barCount) {
        List<LocalDate> dates = new ArrayList<>();
        LocalDate date = LocalDate.parse("2026-01-06");
        while (dates.size() < barCount) {
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY
                && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                dates.add(date);
            }
            date = date.minusDays(1);
        }
        dates.sort(Comparator.naturalOrder());
        var candles = mapper.createArrayNode();
        for (LocalDate tradeDate : dates) {
            candles.add(mapper.createObjectNode()
                .put("trade_date", tradeDate.toString())
                .put("open", "100")
                .put("high", "101")
                .put("low", "99")
                .put("close", "100")
                .put("volume", "1000"));
        }
        return candles;
    }

    private final class FakeStore implements MarketDataPipelineStore {
        private final List<MarketDataInstrument> instruments = new ArrayList<>();
        private final Map<String, HistoryRecord> histories = new HashMap<>();
        private final Map<String, String> statuses = new HashMap<>();
        private final Map<String, String> sourceVersions = new HashMap<>();
        private final Map<String, JsonNode> checkpoints = new HashMap<>();
        private String attestationSourceVersion;

        private FakeStore() {
            checkpoints.put(CATALOG_SOURCE, mapper.createObjectNode()
                .put("running", false)
                .put("completed_at", "2026-01-06T11:30:00Z"));
            statuses.put(CATALOG_SOURCE, "SUCCEEDED");
            sourceVersions.put(CATALOG_SOURCE, CATALOG_VERSION);
        }

        private void addHistory(String key, JsonNode candles) {
            String latest = candles.isEmpty()
                ? null
                : candles.get(candles.size() - 1).path("trade_date").asText();
            histories.put(key, new HistoryRecord(
                key,
                candles,
                candles.size(),
                MarketDataContentHash.sha256(candles, mapper),
                "UPSTOX_HISTORY_V1",
                latest
            ));
        }

        private String status(String source) {
            return statuses.get(source);
        }

        private JsonNode checkpoint(String source) {
            return checkpoints.get(source);
        }

        @Override
        public List<MarketDataInstrument> loadCanonicalInstrumentsAfter(
            String cursor,
            int limit
        ) {
            return instruments.stream()
                .filter(item -> item.instrumentKey().compareTo(cursor) > 0)
                .sorted(Comparator.comparing(MarketDataInstrument::instrumentKey))
                .limit(limit)
                .toList();
        }

        @Override
        public List<HistoryRecord> loadHistoryRecords(String source, List<String> keys) {
            return keys.stream().map(histories::get).filter(java.util.Objects::nonNull).toList();
        }

        @Override
        public JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset) {
            return checkpoints.get(source);
        }

        @Override
        public String loadCheckpointStatus(String source, MarketDataPipelineDataset dataset) {
            return statuses.get(source);
        }

        @Override
        public String loadCheckpointSourceVersion(
            String source,
            MarketDataPipelineDataset dataset
        ) {
            return source.equals(HISTORY_ATTESTATION_SOURCE)
                ? attestationSourceVersion
                : sourceVersions.get(source);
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
            statuses.put(source, status);
            checkpoints.put(source, checkpoint.deepCopy());
            if ("SUCCEEDED".equals(status)) {
                sourceVersions.put(source, sourceVersion);
                if (source.equals(HISTORY_ATTESTATION_SOURCE)) {
                    attestationSourceVersion = sourceVersion;
                }
            }
        }

        @Override
        public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
            return loadCanonicalInstrumentsAfter(cursor, limit);
        }

        @Override
        public Map<String, JsonNode> loadHistories(String source, List<String> keys) {
            return Map.of();
        }

        @Override
        public HistorySourceSummary summarizeHistorySource(String source) {
            return new HistorySourceSummary(histories.size(), histories.size() * 260);
        }

        @Override
        public int upsert(
            MarketDataPipelineDataset dataset,
            String source,
            List<MarketDataPipelineRecord> records
        ) {
            throw new UnsupportedOperationException();
        }
    }
}
