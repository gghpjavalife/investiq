package com.investiq.equities.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.equities.exception.EquityReadPathException;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.marketdata.service.MarketDataCache;
import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketHoursService;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class InvestiqEquityReadServiceTests {
    private static final String UNIVERSE = "NSE_BSE_EQUITIES";
    private static final String LEGACY_UNIVERSE = "ALL_NSE_BSE";
    private static final String PUBLICATION = "jev-stage2-v1-fixture";
    private static final String LEGACY_PUBLICATION = "legacy-import-fixture";
    private static final String INSTRUMENT = "XNSE|ISIN:INE000SYN0001";
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    private static final String MARKET_REGIME_HASH = "e".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void legacySourceFailsClosedWithoutReadingInvestiqTables() {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        InvestiqEquityReadService service = service(store, "legacy");

        assertThatThrownBy(() -> service.summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .extracting("status")
            .isEqualTo(HttpStatus.CONFLICT);
        verify(store, never()).loadActivePublication(anyString());
    }

    @Test
    void validatesPublicationAndCachesRepeatedSummaryPage() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        when(store.loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        )).thenReturn(summaryPage());

        InvestiqEquityReadService service = service(store, "investiq");
        var first = service.summaries("all", 1, 10, "signal", "desc", null);
        var second = service.summaries("all", 1, 10, "signal", "desc", null);

        assertThat(first.total()).isEqualTo(1);
        assertThat(first.rows()).hasSize(1);
        assertThat(first.rows().get(0).instrumentKey()).isEqualTo(INSTRUMENT);
        assertThat(first.rows().get(0).features()).containsEntry("rsi_14", 55.0);
        assertThat(first.cacheStatus()).isEqualTo("MISS");
        assertThat(second.cacheStatus()).isEqualTo("HIT");
        assertThat(first.dataFreshnessAt()).isEqualTo(NOW.minusSeconds(60).toString());
        verify(store).validateActivePublication(UNIVERSE, PUBLICATION);
        verify(store).loadPublicationHashes(UNIVERSE, PUBLICATION);
        verify(store).loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        );
    }

    @Test
    void verifiesWriterHashParityForAnExistingReadyPublication() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        when(store.loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        )).thenReturn(summaryPage());

        var result = service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null);

        assertThat(result.publicationId()).isEqualTo(PUBLICATION);
        verify(store).loadActivePublication(UNIVERSE);
        verify(store).validateActivePublication(UNIVERSE, PUBLICATION);
        verify(store).loadPublicationHashes(UNIVERSE, PUBLICATION);
    }

    @Test
    void rejectsTamperedPublicationRowHash() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        ArrayNode rows = validPublicationHashRows();
        ((ObjectNode) rows.get(0)).put("decision_hash", "tampered-decision-hash");
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION)).thenReturn(publication);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION)).thenReturn(rows);

        assertThatThrownBy(() -> service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("content hash does not match");
    }

    @Test
    void rejectsMissingSnapshotVersionMetadata() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        stats.remove("catalog_source_version");
        publication.put("stats_json", mapper.writeValueAsString(stats));
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION)).thenReturn(publication);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(validPublicationHashRows());

        assertThatThrownBy(() -> service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("incomplete content-hash version metadata");
    }

    @Test
    void readsStaleQuoteAsLastTradeWithoutActionableVerdict() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        ObjectNode page = summaryPage();
        ObjectNode row = (ObjectNode) page.path("rows").get(0);
        row.put("quote_status", "STALE");
        row.put("source_last_trade_price", "98.25");
        row.put("source_last_trade_at", "2025-12-31T10:00:00Z");
        when(store.loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        )).thenReturn(page);

        var result = service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null);

        var publishedRow = result.rows().get(0);
        assertThat(publishedRow.price()).isNull();
        assertThat(publishedRow.quote()).containsEntry("status", "STALE")
            .containsEntry("last_trade_price", new BigDecimal("98.25"))
            .containsEntry("last_trade_at", "2025-12-31T10:00:00Z");
        assertThat(publishedRow.recommendation()).isEqualTo("NOT RATED");
        assertThat(publishedRow.stage2Passed()).isFalse();
        assertThat(publishedRow.horizon()).isEqualTo("NOT_RATED");
    }

    @Test
    void readsHistoricalReferenceWithoutActionableVerdictWhenQuoteUnavailable()
        throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        ObjectNode page = summaryPage();
        ObjectNode row = (ObjectNode) page.path("rows").get(0);
        row.put("quote_status", "DATA_UNAVAILABLE");
        row.put("source_reference_price", "91.75");
        row.put("source_reference_date", "2025-12-31");
        when(store.loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        )).thenReturn(page);

        var result = service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null);

        var publishedRow = result.rows().get(0);
        assertThat(publishedRow.price()).isNull();
        assertThat(publishedRow.quote()).containsEntry("status", "DATA_UNAVAILABLE")
            .containsEntry("price_type", "REFERENCE_PRICE")
            .containsEntry("reference_price", new BigDecimal("91.75"))
            .containsEntry("reference_date", "2025-12-31");
        assertThat(publishedRow.recommendation()).isEqualTo("NOT RATED");
        assertThat(publishedRow.stage2Passed()).isFalse();
        assertThat(publishedRow.horizon()).isEqualTo("NOT_RATED");
    }

    @Test
    void acceptsFreshAttestedHistoryWhenReadingAnActivePublication() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        String catalogCompletedAt = NOW.minusSeconds(60).toString();
        String catalogSourceVersion = "UPSTOX_NSE_FO_MASTER_V1";
        String fingerprint = "c".repeat(64);
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions"))
            .put("history", fingerprint)
            .put("history_mode", "CANONICAL_ATTESTATION");
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        publication.put("catalog_source_version", catalogSourceVersion);
        publication.put("history_attestation_status", "SUCCEEDED");
        publication.put("history_attestation_source_version", fingerprint);
        publication.put("history_attestation_last_succeeded_at", catalogCompletedAt);
        publication.put("history_attestation_checkpoint_json", mapper.writeValueAsString(
            mapper.createObjectNode()
                .put("validation_status", "SUCCEEDED")
                .put("running", false)
                .put("validated_at", catalogCompletedAt)
                .put("completed_at", catalogCompletedAt)
                .put("history_fingerprint", fingerprint)
                .put("expected_canonical_instrument_count", 1)
                .put("validated_canonical_instrument_count", 1)
                .put("exempt_instrument_count", 0)
                .put("latest_validated_trading_date", "2026-01-01")
                .put("catalog_completed_at", catalogCompletedAt)
                .put("catalog_source_version", catalogSourceVersion)
        ));
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION)).thenReturn(publication);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION)).thenReturn(
            mapper.createArrayNode().add(mapper.createObjectNode()
                .put("instrument_key", INSTRUMENT)
                .put("decision_hash", "decision-hash")
                .put("summary_hash", "summary-hash")
                .put("market_regime_hash", MARKET_REGIME_HASH))
        );
        when(store.loadSummaryPage(
            eq(UNIVERSE), eq(PUBLICATION), eq("all"), eq(10), eq(0),
            eq("signal"), eq("desc"), any(JsonNode.class)
        )).thenReturn(summaryPage());
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));

        var response = service(store, "investiq", UNIVERSE, configuredMarketHours())
            .summaries("all", 1, 10, "signal", "desc", null);

        assertThat(response.total()).isEqualTo(1);
        assertThat(response.dataFreshnessAt()).isEqualTo(catalogCompletedAt);
    }

    @Test
    void keepsDegradedAttestedHistoryReadableAndMarksHistoryStale() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        String catalogCompletedAt = NOW.minusSeconds(60).toString();
        String catalogSourceVersion = "UPSTOX_NSE_FO_MASTER_V1";
        String fingerprint = "d".repeat(64);
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions"))
            .put("history", fingerprint)
            .put("history_mode", "CANONICAL_ATTESTATION")
            .put("history_freshness_status", "DEGRADED")
            .put("history_missing_required_trading_date_count", 1);
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        publication.put("catalog_source_version", catalogSourceVersion);
        publication.put("history_attestation_status", "SUCCEEDED");
        publication.put("history_attestation_source_version", fingerprint);
        publication.put("history_attestation_last_succeeded_at", catalogCompletedAt);
        publication.put("history_attestation_checkpoint_json", mapper.writeValueAsString(
            mapper.createObjectNode()
                .put("validation_status", "SUCCEEDED")
                .put("running", false)
                .put("validated_at", catalogCompletedAt)
                .put("completed_at", catalogCompletedAt)
                .put("history_fingerprint", fingerprint)
                .put("expected_canonical_instrument_count", 2)
                .put("validated_canonical_instrument_count", 2)
                .put("exempt_instrument_count", 0)
                .put("freshness_status", "DEGRADED")
                .put("missing_required_trading_date_count", 1)
                .put("latest_validated_trading_date", "2025-12-31")
                .put("catalog_completed_at", catalogCompletedAt)
                .put("catalog_source_version", catalogSourceVersion)
        ));
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION)).thenReturn(publication);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION)).thenReturn(
            mapper.createArrayNode().add(mapper.createObjectNode()
                .put("instrument_key", INSTRUMENT)
                .put("decision_hash", "decision-hash")
                .put("summary_hash", "summary-hash")
                .put("market_regime_hash", MARKET_REGIME_HASH))
        );
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));

        var catalog = service(store, "investiq", UNIVERSE, configuredMarketHours())
            .catalog();

        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.stats().get("stale_sources")).isEqualTo(List.of("history"));
    }

    @Test
    void rejectsIncompletePublicationBeforeRequestingRows() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION)).thenReturn(
            validPublication().put("status", "STAGING")
        );

        assertThatThrownBy(() -> service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("not valid");
        verify(store, never()).loadSummaryCandidates(
            anyString(), anyString(), anyString(), anyString(), anyString(),
            any(JsonNode.class)
        );
    }

    @Test
    void rejectsMissingActivePublicationWithoutReturningLegacyData() {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(null);

        assertThatThrownBy(() -> service(store, "investiq")
            .summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .extracting("status")
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        verify(store, never()).loadSummaryCandidates(
            anyString(), anyString(), anyString(), anyString(), anyString(),
            any(JsonNode.class)
        );
    }

    @Test
    void readsMigratedLegacyPublicationUsingItsConfiguredUniverseKey() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        when(store.loadActivePublication(LEGACY_UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", LEGACY_PUBLICATION)
        );
        when(store.validateActivePublication(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(legacyPublication());
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "legacy-row-hash")
            .put("summary_hash", "legacy-row-hash");
        when(store.loadPublicationHashes(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));
        when(store.loadSummaryCandidates(
            eq(LEGACY_UNIVERSE), eq(LEGACY_PUBLICATION), eq("all"),
            eq("symbol"), eq("asc"), any(JsonNode.class)
        )).thenReturn(candidateRows(legacySummaryPage()));
        when(store.loadLegacySpreadGateInputs(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(spreadInputs(1.0));

        var response = service(store, "investiq", LEGACY_UNIVERSE)
            .summaries("all", 1, 10, "signal", "desc", null);

        assertThat(response.total()).isEqualTo(1);
        assertThat(response.publicationId()).isEqualTo(LEGACY_PUBLICATION);
        assertThat(response.dataFreshnessAt()).isEqualTo("2026-01-01T11:59:00Z");
        var row = response.rows().get(0);
        assertThat(row.price()).isEqualTo(100.5);
        assertThat(row.dailyChangePct()).isEqualTo(-0.20247737017625952);
        assertThat(row.rsi14()).isEqualTo(33.47);
        assertThat(row.relativeVolume()).isEqualTo(0.7);
        assertThat(row.signalScore()).isZero();
        assertThat(row.recommendation()).isEqualTo("REJECTED");
        assertThat(row.stage2Passed()).isFalse();
        assertThat(row.horizon()).isEqualTo("3Y+");
        assertThat(((Number) row.features().get("return_1d_pct")).doubleValue())
            .isEqualTo(-0.20247737017625952);
        verify(store).loadActivePublication(LEGACY_UNIVERSE);
        verify(store).loadSummaryCandidates(
            eq(LEGACY_UNIVERSE), eq(LEGACY_PUBLICATION), eq("all"),
            eq("symbol"), eq("asc"), any(JsonNode.class)
        );
    }

    @Test
    void rejectsMigratedLegacyPublicationWithIncompleteSummaryCount() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        when(store.loadActivePublication(LEGACY_UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", LEGACY_PUBLICATION)
        );
        when(store.validateActivePublication(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(legacyPublication().put("summaries_count", 0));

        assertThatThrownBy(() -> service(store, "investiq", LEGACY_UNIVERSE)
            .summaries("all", 1, 10, "signal", "desc", null))
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("incomplete");
        verify(store, never()).loadSummaryCandidates(
            anyString(), anyString(), anyString(), anyString(), anyString(),
            any(JsonNode.class)
        );
    }

    @Test
    void evaluatesLegacyJevFromPersistedTechnicalFeatures() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        when(store.loadActivePublication(LEGACY_UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", LEGACY_PUBLICATION)
        );
        when(store.validateActivePublication(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(legacyPublication());
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "legacy-row-hash")
            .put("summary_hash", "legacy-row-hash");
        when(store.loadPublicationHashes(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));
        when(store.loadSummaryCandidates(
            eq(LEGACY_UNIVERSE), eq(LEGACY_PUBLICATION), eq("all"),
            eq("symbol"), eq("asc"), any(JsonNode.class)
        )).thenReturn(candidateRows(legacyJevSummaryPage()));
        when(store.loadLegacySpreadGateInputs(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(spreadInputs(0.1));

        var response = service(store, "investiq", LEGACY_UNIVERSE)
            .summaries("all", 1, 10, "signal", "desc", null);

        assertThat(response.rows().get(0).signalScore()).isEqualTo(100);
        assertThat(response.rows().get(0).recommendation()).isEqualTo("STRONG BUY");
        assertThat(response.rows().get(0).positiveChecks()).isEqualTo(17);
        assertThat(response.rows().get(0).stage2Passed()).isTrue();
        assertThat(response.rows().get(0).horizon()).isEqualTo("3–12M • 3Y+");
    }

    @Test
    void migratedFilteringSortingAndPaginationUseRecalculatedJevValues() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode strongBuy = (ObjectNode) legacyJevSummaryPage().path("rows").get(0).deepCopy();
        strongBuy.put("ticker", "ZZZ");
        strongBuy.put("instrument_key", "XNSE|ISIN:INE000SYN0002");
        strongBuy.put("source_signal_tier", "REJECTED");
        strongBuy.put("source_stage2_passed", 0);

        ObjectNode rejected = (ObjectNode) strongBuy.deepCopy();
        rejected.put("ticker", "AAA");
        rejected.put("instrument_key", "XNSE|ISIN:INE000SYN0003");
        rejected.put("is_locked", 1);
        ArrayNode candidates = mapper.createArrayNode().add(rejected).add(strongBuy);
        stubLegacyPublication(store, candidates);

        InvestiqEquityReadService service = service(store, "investiq", LEGACY_UNIVERSE);
        ObjectNode readyAi = mapper.createObjectNode().put("quickFilter", "ready-ai");
        var ready = service.summaries("all", 1, 1, "signal", "desc", readyAi.toString());

        assertThat(ready.total()).isEqualTo(1);
        assertThat(ready.rows()).hasSize(1);
        assertThat(ready.rows().get(0).ticker()).isEqualTo("ZZZ");
        assertThat(ready.rows().get(0).recommendation()).isEqualTo("STRONG BUY");
        assertThat(ready.rows().get(0).stage2Passed()).isTrue();
        assertThat(ready.rows().get(0).positiveChecks()).isGreaterThanOrEqualTo(8);

        ObjectNode effectiveDecisionFilter = mapper.createObjectNode();
        effectiveDecisionFilter.putObject("columns")
            .putObject("raw:decision:signal_tier")
            .put("selected", "STRONG_BUY");
        var effectiveDecision = service.summaries(
            "all", 1, 10, "signal", "desc", effectiveDecisionFilter.toString()
        );
        assertThat(effectiveDecision.total()).isEqualTo(1);
        assertThat(effectiveDecision.rows()).extracting("ticker").containsExactly("ZZZ");

        var firstPage = service.summaries("all", 1, 1, "signal", "desc", null);
        var secondPage = service.summaries("all", 2, 1, "signal", "desc", null);
        assertThat(firstPage.total()).isEqualTo(2);
        assertThat(firstPage.rows()).extracting("ticker").containsExactly("ZZZ");
        assertThat(secondPage.total()).isEqualTo(2);
        assertThat(secondPage.rows()).extracting("ticker").containsExactly("AAA");
        assertThat(secondPage.rows().get(0).recommendation()).isEqualTo("REJECTED");

        ObjectNode noMatches = mapper.createObjectNode();
        noMatches.putObject("columns").putObject("signal").put("selected", "STRONG SELL");
        var empty = service.summaries("all", 1, 10, "signal", "desc", noMatches.toString());
        assertThat(empty.total()).isZero();
        assertThat(empty.rows()).isEmpty();
    }

    @Test
    void detailsAreLoadedOnlyForTheRequestedInstrument() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        when(store.loadSummaryDetails(UNIVERSE, PUBLICATION, INSTRUMENT))
            .thenReturn(detailRecord());

        var response = service(store, "investiq").details(INSTRUMENT);

        assertThat(response.publicationId()).isEqualTo(PUBLICATION);
        assertThat(response.row().instrumentKey()).isEqualTo(INSTRUMENT);
        assertThat(response.row().features()).containsEntry("sma_50", 179.13);
        JsonNode readiness = mapper.valueToTree(
            response.row().features().get("history_readiness")
        );
        assertThat(readiness.path("status").asText()).isEqualTo("PARTIAL");
        assertThat(readiness.path("bars_available").asInt()).isEqualTo(100);
        assertThat(readiness.path("unavailable_indicators").path("sma_200").asInt())
            .isEqualTo(200);
        assertThat(response.sourceRecords().path("candles").isNull()).isTrue();
        verify(store).loadSummaryDetails(UNIVERSE, PUBLICATION, INSTRUMENT);
    }

    private InvestiqEquityReadService service(EquityPublicationStore store, String source) {
        return service(store, source, UNIVERSE);
    }

    private InvestiqEquityReadService service(
        EquityPublicationStore store,
        String source,
        String universe
    ) {
        return service(store, source, universe, new MarketHoursService(
            new MarketTradingCalendarService(Clock.fixed(NOW, ZoneOffset.UTC)),
            Clock.fixed(NOW, ZoneOffset.UTC)
        ));
    }

    private InvestiqEquityReadService service(
        EquityPublicationStore store,
        String source,
        String universe,
        MarketHoursService marketHours
    ) {
        return service(store, source, universe, marketHours, true);
    }

    private InvestiqEquityReadService service(
        EquityPublicationStore store,
        String source,
        String universe,
        MarketHoursService marketHours,
        boolean enforceFreshness
    ) {
        return new InvestiqEquityReadService(
            store,
            new MarketDataCache(Clock.fixed(NOW, ZoneOffset.UTC), 64, 1_000_000),
            mapper,
            Clock.fixed(NOW, ZoneOffset.UTC),
            marketHours,
            new EquityReadSourceProperties(source),
            universe,
            enforceFreshness
        );
    }

    private MarketHoursService configuredMarketHours() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(clock);
        calendar.refresh(List.of(new MarketTradingCalendarSnapshot(
            MarketExchange.NSE,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2025-01-01"),
            LocalDate.parse("2026-12-31"),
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
            LocalDate.parse("2026-01-01")
        )));
        return new MarketHoursService(calendar, clock);
    }

    private ObjectNode legacyPublication() {
        return mapper.createObjectNode()
            .put("publication_id", LEGACY_PUBLICATION)
            .put("source", "LEGACY_GGHP_SCANNER")
            .put("published_at", "2026-01-01 11:59:00.000+00:00")
            .put("total_symbols", 1)
            .put("stats_json", "{}")
            .put("status", "READY")
            .put("content_hash", "legacy-metadata-hash")
            .putNull("source_version")
            .put("summaries_count", 1)
            .put("decisions_count", 1)
            .put("calculation_versions", 1)
            .put("calculation_version", "LEGACY_IMPORT_V1")
            .put("configuration_hashes", 1)
            .put("configuration_hash", "LEGACY_GGHP_V1");
    }

    private void stubLegacyPublication(EquityPublicationStore store, ArrayNode candidates)
        throws Exception {
        int count = candidates.size();
        when(store.loadActivePublication(LEGACY_UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", LEGACY_PUBLICATION)
        );
        when(store.validateActivePublication(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(legacyPublication().put("total_symbols", count)
                .put("summaries_count", count).put("decisions_count", count));
        ArrayNode hashes = mapper.createArrayNode();
        for (JsonNode candidate : candidates) {
            hashes.add(mapper.createObjectNode()
                .put("instrument_key", candidate.path("instrument_key").asText())
                .put("decision_hash", "legacy-row-hash")
                .put("summary_hash", "legacy-row-hash"));
        }
        when(store.loadPublicationHashes(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(hashes);
        when(store.loadSummaryCandidates(
            eq(LEGACY_UNIVERSE), eq(LEGACY_PUBLICATION), eq("all"),
            eq("symbol"), eq("asc"), any(JsonNode.class)
        )).thenReturn(candidates);
        when(store.loadLegacySpreadGateInputs(LEGACY_UNIVERSE, LEGACY_PUBLICATION))
            .thenReturn(spreadInputs(0.1, count));
    }

    private ArrayNode candidateRows(ObjectNode page) {
        return (ArrayNode) page.path("rows");
    }

    private ArrayNode spreadInputs(double spreadPct) {
        return spreadInputs(spreadPct, 1);
    }

    private ArrayNode spreadInputs(double spreadPct, int count) {
        ArrayNode spreads = mapper.createArrayNode();
        for (int index = 0; index < count; index++) {
            spreads.add(mapper.createObjectNode().put("spread_pct", spreadPct));
        }
        return spreads;
    }

    private void stubValidPublication(EquityPublicationStore store) throws Exception {
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(validPublication());
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(validPublicationHashRows());
    }

    private ObjectNode validPublication() throws Exception {
        String completed = NOW.minusSeconds(60).toString();
        String catalogSourceVersion = "UPSTOX_NSE_FO_MASTER_V1";
        ObjectNode sourceVersions = mapper.createObjectNode()
            .put("catalog", completed)
            .put("history", completed)
            .put("quotes", completed)
            .put("fundamentals", completed)
            .put("macro", completed);
        String configurationHash = "fixture-configuration";
        ObjectNode stats = mapper.createObjectNode()
            .put("total_symbols", 1)
            .put("calculation_version", "jev-stage2-v1")
            .put("configuration_hash", configurationHash)
            .put("catalog_source_version", catalogSourceVersion)
            .set("source_versions", sourceVersions);
        String statsJson = mapper.writeValueAsString(stats);
        return mapper.createObjectNode()
            .put("publication_id", PUBLICATION)
            .put("source", "INVESTIQ_JAVA")
            .put("published_at", completed)
            .put("total_symbols", 1)
            .put("stats_json", statsJson)
            .put("status", "READY")
            .put("content_hash", snapshotHash(
                completed,
                catalogSourceVersion,
                completed,
                completed,
                completed
            ))
            .put("source_version", "jev-stage2-v1")
            .put("summaries_count", 1)
            .put("decisions_count", 1)
            .put("calculation_versions", 1)
            .put("calculation_version", "jev-stage2-v1")
            .put("configuration_hashes", 1)
            .put("configuration_hash", configurationHash)
            .put("catalog_source_version", completed)
            .put("catalog_last_succeeded_at", completed)
            .put("history_source_version", completed)
            .put("history_last_succeeded_at", completed)
            .put("quotes_source_version", completed)
            .put("quotes_last_succeeded_at", completed)
            .put("fundamentals_source_version", completed)
            .put("fundamentals_last_succeeded_at", completed)
            .put("macro_source_version", completed)
            .put("macro_last_succeeded_at", completed);
    }

    @Test
    void acceptsCatalogSourceVersionLabelAndFreshCatalogTimestamp() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        String completed = NOW.minusSeconds(60).toString();
        ObjectNode publication = validPublication();
        publication.put("catalog_source_version",
            "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG");
        publication.put("catalog_last_succeeded_at", completed);
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions")).put("catalog", completed);
        stats.put("catalog_source_version", "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG");
        stats.put("catalog_completeness", "DEGRADED_BSE");
        stats.putArray("warnings").add("BSE catalog is incomplete.");
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));

        var catalog = service(store, "investiq").catalog();
        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.stats()).doesNotContainKey("stale_sources");
        assertThat(catalog.stats().get("catalog_completeness")).isEqualTo("DEGRADED_BSE");
        assertThat(catalog.stats().get("warnings"))
            .isEqualTo(List.of("BSE catalog is incomplete."));
    }

    @Test
    void keepsStaleCatalogReadableAndMarksPublicationStale() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        String stale = NOW.minus(Duration.ofHours(13)).toString();
        ObjectNode publication = validPublication();
        publication.put("catalog_last_succeeded_at", stale);
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions")).put("catalog", stale);
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));

        var catalog = service(store, "investiq").catalog();

        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.stats().get("stale_sources")).isEqualTo(List.of("catalog"));
        assertThat(catalog.publishedAt()).isEqualTo(NOW.minusSeconds(60).toString());
    }

    @Test
    void localFreshnessOverrideKeepsReadyPublicationReadableWhenSourcesAreOld()
        throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        String stale = NOW.minus(Duration.ofDays(30)).toString();
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ObjectNode versions = (ObjectNode) stats.path("source_versions");
        for (String source : List.of("catalog", "history", "quotes", "fundamentals", "macro")) {
            versions.put(source, stale);
            publication.put(source + "_source_version", stale);
            publication.put(source + "_last_succeeded_at", stale);
        }
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));

        var catalog = service(
            store,
            "investiq",
            UNIVERSE,
            configuredMarketHours(),
            false
        ).catalog();

        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.publishedAt()).isEqualTo(NOW.minusSeconds(60).toString());
    }

    @Test
    void rejectsCatalogCheckpointTimestampMismatch() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions"))
            .put("catalog", NOW.minusSeconds(120).toString());
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);

        assertThatThrownBy(() -> service(store, "investiq").catalog())
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("missing or changed catalog data");
        verify(store, never()).loadPublishedCatalog(anyString(), anyString());
    }

    @Test
    void rejectsMissingCatalogRowsForReadyPublication() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        stubValidPublication(store);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode());

        assertThatThrownBy(() -> service(store, "investiq").catalog())
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("catalog is incomplete");
    }

    @Test
    void keepsStaleQuotesReadableAndMarksPublicationStale() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        String stale = NOW.minus(Duration.ofHours(2)).toString();
        ObjectNode publication = validPublication();
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions")).put("quotes", stale);
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        publication.put("quotes_source_version", stale);
        publication.put("quotes_last_succeeded_at", stale);
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));

        var catalog = service(store, "investiq").catalog();

        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.stats().get("stale_sources")).isEqualTo(List.of("quotes"));
    }

    @Test
    void keepsImmutablePublicationReadableAndReportsNewerQuoteVersion() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        String capturedVersion = NOW.minusSeconds(120).toString();
        String currentVersion = NOW.minusSeconds(30).toString();
        String lastSucceededAt = NOW.minusSeconds(29).toString();
        ObjectNode publication = validPublication();
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        ((ObjectNode) stats.path("source_versions")).put("quotes", capturedVersion);
        publication.put("stats_json", mapper.writeValueAsString(stats));
        refreshSnapshotHash(publication);
        publication.put("quotes_source_version", currentVersion);
        publication.put("quotes_last_succeeded_at", lastSucceededAt);
        publication.put("quotes_status", "RUNNING");
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);
        ObjectNode catalogRow = mapper.createObjectNode()
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE")
            .put("sector", "TEST")
            .put("is_fno", 0);
        when(store.loadPublishedCatalog(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(catalogRow));
        ObjectNode hashes = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH);
        when(store.loadPublicationHashes(UNIVERSE, PUBLICATION))
            .thenReturn(mapper.createArrayNode().add(hashes));

        var catalog = service(store, "investiq").catalog();

        assertThat(catalog.totalSymbols()).isEqualTo(1);
        assertThat(catalog.stats().get("stale_sources")).isEqualTo(List.of("quotes"));
        assertThat(catalog.stats().get("source_version_mismatches"))
            .isEqualTo(List.of("quotes"));
        assertThat(catalog.stats().get("source_version_mismatch_details").toString())
            .contains(capturedVersion, currentVersion, lastSucceededAt, "RUNNING");
        JsonNode returnedStats = mapper.valueToTree(catalog.stats());
        assertThat(returnedStats.path("source_versions").path("quotes").asText())
            .isEqualTo(capturedVersion);
    }

    @Test
    void rejectsQuoteCheckpointVersionOlderThanCapturedPublication() throws Exception {
        EquityPublicationStore store = mock(EquityPublicationStore.class);
        ObjectNode publication = validPublication();
        publication.put(
            "quotes_source_version",
            NOW.minusSeconds(90).toString()
        );
        publication.put(
            "quotes_last_succeeded_at",
            NOW.minusSeconds(89).toString()
        );
        when(store.loadActivePublication(UNIVERSE)).thenReturn(
            mapper.createObjectNode().put("publication_id", PUBLICATION)
        );
        when(store.validateActivePublication(UNIVERSE, PUBLICATION))
            .thenReturn(publication);

        assertThatThrownBy(() -> service(store, "investiq").catalog())
            .isInstanceOf(EquityReadPathException.class)
            .hasMessageContaining("newer quotes version than the current checkpoint");
        verify(store, never()).loadPublishedCatalog(anyString(), anyString());
    }

    private ArrayNode validPublicationHashRows() {
        return mapper.createArrayNode().add(mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("decision_hash", "decision-hash")
            .put("summary_hash", "summary-hash")
            .put("market_regime_hash", MARKET_REGIME_HASH));
    }

    private String snapshotHash(
        String catalogVersion,
        String catalogSourceVersion,
        String historyVersion,
        String quoteVersion,
        String fundamentalsVersion
    ) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(INSTRUMENT.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update("decision-hash".getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
        digest.update("summary-hash".getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
        ArrayNode snapshotVersionInputs = mapper.createArrayNode()
            .add(catalogVersion)
            .add(catalogSourceVersion)
            .add(historyVersion)
            .add(quoteVersion)
            .add(fundamentalsVersion)
            .add(MARKET_REGIME_HASH);
        byte[] snapshotVersion = MessageDigest.getInstance("SHA-256")
            .digest(snapshotVersionInputs.toString().getBytes(StandardCharsets.UTF_8));
        digest.update(HexFormat.of().formatHex(snapshotVersion).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private void refreshSnapshotHash(ObjectNode publication) throws Exception {
        ObjectNode stats = (ObjectNode) mapper.readTree(publication.path("stats_json").asText());
        JsonNode versions = stats.path("source_versions");
        publication.put("content_hash", snapshotHash(
            versions.path("catalog").asText(),
            stats.path("catalog_source_version").asText(),
            versions.path("history").asText(),
            versions.path("quotes").asText(),
            versions.path("fundamentals").asText()
        ));
    }

    private ObjectNode summaryPage() {
        ObjectNode row = mapper.createObjectNode()
            .put("instrument_key", INSTRUMENT)
            .put("ticker", "SYNTHETIC")
            .put("exchange", "NSE")
            .put("sector", "Technology")
            .put("is_fno", 0)
            .put("last_price_decimal", "100.50")
            .put("change_pct_decimal", "1.25")
            .put("return_1m_pct_decimal", "4.5")
            .put("return_3m_pct_decimal", "8.5")
            .put("volume_decimal", "12000")
            .put("piotroski_f", 8)
            .put("altman_z", 2.5)
            .put("promoter_pledge_pct_decimal", "0")
            .put("positive_checks", 18)
            .put("score", 92)
            .put("verdict", "BUY")
            .put("horizon", "SHORT + LONG")
            .put("fund_grade_label", "A")
            .put("gate_reason", "All gates passed")
            .put("stage2_passed", 1)
            .put("is_locked", 0)
            .put("history_bars", 100)
            .put("calculated_at", NOW.minusSeconds(30).toString())
            .put("display_name", "Synthetic Corporation")
            .put("indicators_json", "{\"rsi_14\":55.0,\"rvol_20\":1.3}");
        return mapper.createObjectNode().put("total", 1)
            .set("rows", mapper.createArrayNode().add(row));
    }

    private ObjectNode legacySummaryPage() {
        ObjectNode row = (ObjectNode) summaryPage().path("rows").get(0).deepCopy();
        row.put("calculation_version", "LEGACY_IMPORT_V1");
        row.put("horizon", "LONG-TERM");
        row.put("change_pct_decimal", "0");
        row.put("return_1d_pct_decimal", "-0.20247737017625952");
        row.putNull("score");
        row.putNull("verdict");
        row.putNull("stage2_passed");
        row.put("indicators_json", "{\"adx_14\":18.52,\"choppiness_14\":53.95}");
        row.put("source_signal_tier", "REJECTED");
        row.put("source_signal_score", 0);
        row.put("source_stage2_passed", 0);
        row.put("source_rsi_14", 33.47);
        row.put("source_rvol_20", 0.7);
        return mapper.createObjectNode().put("total", 1)
            .set("rows", mapper.createArrayNode().add(row));
    }

    private ObjectNode legacyJevSummaryPage() throws Exception {
        ObjectNode row = (ObjectNode) summaryPage().path("rows").get(0).deepCopy();
        row.put("calculation_version", "LEGACY_IMPORT_V1");
        row.put("horizon", "SHORT + LONG");
        row.put("last_price_decimal", "100");
        row.put("change_pct_decimal", "0");
        row.put("spread_pct_decimal", "0.1");
        row.put("volume_decimal", "100000");
        row.put("adx_14", 20);
        row.put("choppiness_14", 55);
        row.put("piotroski_f", 8);
        row.put("altman_z", 3);
        row.put("promoter_pledge_pct_decimal", "1");
        row.put("is_locked", 0);
        row.put("source_features_json", mapper.writeValueAsString(mapper.createObjectNode()
            .put("last_price", 100)
            .put("sma_20", 90)
            .put("sma_50", 90)
            .put("sma_200", 80)
            .put("ema_21", 95)
            .put("macd_line", 2)
            .put("macd_signal", 1)
            .put("macd_hist", 1)
            .put("rsi_14", 60)
            .put("above_vwap", true)
            .put("bb_upper", 110)
            .put("bb_lower", 80)
            .put("bb_width_pct", 10)
            .put("atr_14", 1)
            .put("atr_percentile", 25)
            .put("squeeze_alert", false)
            .put("adx_14", 20)
            .put("choppiness_14", 55)
            .put("mfi_14", 60)
            .put("vpt", 100)
            .put("rvol_20", 1.8)
            .put("stoch_k", 50)
            .put("roc_10", 1)
            .put("dist_52w_high_pct", -5)));
        row.put("source_scanner_fields_json", "{}");
        row.put("source_quote_json", "{}");
        row.put("source_failed_short_json", "[]");
        row.put("source_failed_long_json", "[]");
        return mapper.createObjectNode().put("total", 1)
            .set("rows", mapper.createArrayNode().add(row));
    }

    private ObjectNode detailRecord() throws Exception {
        ObjectNode rowPayload = mapper.createObjectNode()
            .put("history_bars", 100)
            .put("fund_grade_label", "A");
        rowPayload.putObject("instrument")
            .put("ticker", "SYNTHETIC")
            .put("instrument_key", INSTRUMENT)
            .put("exchange", "NSE");
        rowPayload.putObject("quote").put("last_price", 100.5);
        ObjectNode features = rowPayload.putObject("features")
            .put("rsi_14", 55.0)
            .put("sma_50", 179.13);
        features.set("history_readiness", mapper.createObjectNode()
            .put("status", "PARTIAL")
            .put("bars_available", 100)
            .put("technical_screen_minimum_bars", 50)
            .set("unavailable_indicators", mapper.createObjectNode()
                .put("sma_200", 200)
                .put("dist_52w_high_pct", 252)));
        rowPayload.putObject("fundamentals").put("piotroski_f", 8);
        rowPayload.putObject("decision").put("passed", true);
        rowPayload.putObject("market_regime").put("regime", "bull");
        rowPayload.putObject("enrichment").put("news_and_consensus", mapper.createObjectNode());

        return mapper.createObjectNode()
            .put("publication_id", PUBLICATION)
            .put("instrument_key", INSTRUMENT)
            .put("ticker", "SYNTHETIC")
            .put("exchange", "NSE")
            .put("sector", "Technology")
            .put("is_fno", 0)
            .put("last_price_decimal", "100.50")
            .put("change_pct_decimal", "1.25")
            .put("return_1m_pct_decimal", "4.5")
            .put("return_3m_pct_decimal", "8.5")
            .put("volume_decimal", "12000")
            .put("piotroski_f", 8)
            .put("altman_z", 2.5)
            .put("promoter_pledge_pct_decimal", "0")
            .put("positive_checks", 18)
            .put("score", 92)
            .put("verdict", "BUY")
            .put("horizon", "SHORT + LONG")
            .put("stage2_passed", 1)
            .put("is_locked", 0)
            .put("calculated_at", NOW.minusSeconds(30).toString())
            .put("display_name", "Synthetic Corporation")
            .put("provider_ids_json", "{}")
            .put("source_payload_json", "{}")
            .put("indicators_json", "{\"rsi_14\":55.0}")
            .put("row_payload_json", mapper.writeValueAsString(rowPayload));
    }
}
