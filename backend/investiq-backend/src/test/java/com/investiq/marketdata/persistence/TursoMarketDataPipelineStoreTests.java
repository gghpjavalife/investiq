package com.investiq.marketdata.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.service.MarketDataPipelineDataset;
import com.investiq.marketdata.service.MarketDataPipelineRecord;
import com.investiq.marketdata.service.MarketDataPipelineStore.HistorySourceSummary;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TursoMarketDataPipelineStoreTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void catalogMarkerCleanupClearsOnlyObsoleteInsufficientMarkers() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);

        store.clearInsufficientHistoryMarkers();
        store.clearInsufficientHistoryMarkers();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso, org.mockito.Mockito.times(2))
            .executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("json_extract(source_payload_json, '$.history_status.status')")
            .contains("'INSUFFICIENT_HISTORY'")
            .contains("FROM investiq_equity_history h")
            .contains("h.bar_count >= 260")
            .contains("json_array_length(h.candles_json) >= 260")
            .doesNotContain("NO_HISTORY_AVAILABLE");
    }

    @Test
    void loadsCatalogSourceVersionReadOnly() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(mapper.createObjectNode()
                .put("source_version", "UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG")));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);

        assertThat(store.loadCheckpointSourceVersion(
            "UPSTOX+BSE",
            MarketDataPipelineDataset.INSTRUMENT_CATALOG
        )).isEqualTo("UPSTOX_FNO_MASTER_WITH_INCOMPLETE_BSE_CATALOG");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("SELECT source_version FROM investiq_source_sync_state")
            .doesNotContain("UPDATE", "INSERT", "DELETE");
        assertThat(args.getValue()).containsExactly(
            "UPSTOX+BSE",
            "INSTRUMENT_CATALOG"
        );
    }

    @Test
    void canonicalHistoryAttestationSelectsOnlyActiveUpstoxEquities() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);

        assertThat(store.loadCanonicalInstrumentsAfter("", 25)).isEmpty();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("WHERE is_active = 1")
            .contains("identity_source = 'UPSTOX'")
            .contains("instrument_key LIKE 'NSE_EQ|%'")
            .contains("instrument_key LIKE 'BSE_EQ|%'")
            .contains("ORDER BY instrument_key LIMIT ?")
            .doesNotContain("UPDATE", "INSERT", "DELETE");
        assertThat(args.getValue()).containsExactly("", 25);
    }

    @Test
    void summarizesAllRowsAndCandlesForAHistorySourceWithAReadOnlyQuery() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode()
            .put("record_count", 3)
            .put("candle_count", 19);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);

        HistorySourceSummary summary =
            store.summarizeHistorySource("LEGACY_GGHP_RECONCILED");

        assertThat(summary.recordCount()).isEqualTo(3);
        assertThat(summary.candleCount()).isEqualTo(19);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("SELECT COUNT(*)")
            .contains("json_array_length(candles_json)")
            .contains("FROM investiq_equity_history WHERE source = ?")
            .doesNotContain("DELETE", "UPDATE", "INSERT");
        assertThat(args.getValue()).containsExactly("LEGACY_GGHP_RECONCILED");
    }

    @Test
    void historyUpsertUsesHashGuardAndPreservesExactCandleJson() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(1));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);
        ArrayNode candles = mapper.createArrayNode();
        ObjectNode candle = mapper.createObjectNode();
        candle.put("trade_date", "2026-01-05");
        candle.put("open", "123.45000001");
        candle.put("high", "124.00000002");
        candle.put("low", "122.90000003");
        candle.put("close", "123.75000004");
        candle.put("volume", "1000");
        candles.add(candle);
        MarketDataPipelineRecord record = new MarketDataPipelineRecord(
            "NSE_EQ|INE000000001",
            "NSE_EQ|INE000000001",
            "TEST",
            "NSE",
            "XNSE",
            candles,
            Instant.parse("2026-01-06T12:00:00Z"),
            null,
            null
        );

        assertThat(store.upsert(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            "UPSTOX",
            List.of(record)
        )).isEqualTo(1);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("ON CONFLICT(instrument_key, source)")
            .contains("content_hash IS NOT excluded.content_hash")
            .contains("RETURNING 1 AS changed");
        assertThat(args.getValue()).contains(candles.toString());
    }

    @Test
    void quoteUpsertTargetsOnlyTheInvestiqQuoteTable() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(1));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);
        ObjectNode quote = mapper.createObjectNode();
        quote.put("last_price", "123.45");
        quote.put("change_pct", "1.25");
        quote.put("volume", "1000");
        MarketDataPipelineRecord record = new MarketDataPipelineRecord(
            "NSE_EQ|INE000000001",
            "NSE_EQ|INE000000001",
            "TEST",
            "NSE",
            "XNSE",
            quote,
            Instant.parse("2026-01-06T12:00:00Z"),
            null,
            null
        );

        assertThat(store.upsert(
            MarketDataPipelineDataset.EQUITY_QUOTES,
            "UPSTOX",
            List.of(record)
        )).isEqualTo(1);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("INSERT INTO investiq_equity_prices")
            .contains("ON CONFLICT(instrument_key, source)")
            .contains("content_hash IS NOT excluded.content_hash")
            .doesNotContain("equity_scanner_features", "equity_scanner_meta");
    }

    @Test
    void catalogUpsertPersistsFnoEligibilityOnlyToInvestiqInstruments() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(1));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 100, 1024);
        ObjectNode instrument = mapper.createObjectNode()
            .put("instrument_key", "NSE_EQ|INE0000000001")
            .put("trading_symbol", "ALPHA")
            .put("segment", "NSE_EQ")
            .put("instrument_type", "EQ")
            .put("is_fno", true)
            .put("is_fno_source", "UPSTOX_NSE_FO_MASTER_V1");
        MarketDataPipelineRecord record = new MarketDataPipelineRecord(
            "NSE_EQ|INE0000000001",
            "NSE_EQ|INE0000000001",
            "ALPHA",
            "NSE",
            "XNSE",
            instrument,
            Instant.parse("2026-01-06T12:00:00Z"),
            null,
            "UPSTOX_NSE_FO_MASTER_V1"
        );

        assertThat(store.upsert(
            MarketDataPipelineDataset.INSTRUMENT_CATALOG,
            "UPSTOX+BSE",
            List.of(record)
        )).isEqualTo(1);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("INSERT INTO investiq_instruments")
            .doesNotContain("equity_scanner_features", "equity_scanner_meta");
        assertThat(args.getValue()).contains(instrument.toString());
    }

    @Test
    void instrumentPagesIncludeCatalogEligibilityFreshnessCheckpoint() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode()
            .put("instrument_key", "NSE_EQ|INE0000000001")
            .put("ticker", "ALPHA")
            .put("exchange", "NSE")
            .put("mic", "XNSE")
            .put("source_payload_json",
                "{\"is_fno\":true,\"is_fno_source\":\"UPSTOX_NSE_FO_MASTER_V1\"}")
            .put("provider_ids_json", "{}")
            .put("instrument_catalog_status", "SUCCEEDED")
            .put("instrument_catalog_source_version", "UPSTOX_NSE_FO_MASTER_V1")
            .put("instrument_catalog_last_succeeded_at", "2026-01-06T12:00:00Z");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        var instruments = store.loadInstrumentsAfter("", 10);

        assertThat(instruments).hasSize(1);
        assertThat(instruments.get(0).instrumentCatalogStatus()).isEqualTo("SUCCEEDED");
        assertThat(instruments.get(0).instrumentCatalogSourceVersion())
            .isEqualTo("UPSTOX_NSE_FO_MASTER_V1");
        assertThat(instruments.get(0).instrumentCatalogLastSucceededAt())
            .isEqualTo(Instant.parse("2026-01-06T12:00:00Z"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), anyList());
        assertThat(sql.getValue())
            .contains("FROM investiq_instruments")
            .contains("FROM investiq_source_sync_state")
            .contains("source = 'UPSTOX+BSE'")
            .doesNotContain("equity_scanner_features");
    }

    @Test
    void ordinaryHistoryInstrumentPagesSelectOnlyActiveUpstoxIdentities() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode()
            .put("instrument_key", "NSE_EQ|INE0000000001")
            .put("ticker", "ALPHA")
            .put("exchange", "NSE")
            .put("mic", "XNSE")
            .put("source_payload_json", "{}")
            .put("provider_ids_json", "{}");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        assertThat(store.loadCanonicalInstrumentsAfter("", 10))
            .extracting(instrument -> instrument.instrumentKey())
            .containsExactly("NSE_EQ|INE0000000001");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("FROM investiq_instruments")
            .contains("WHERE is_active = 1 AND identity_source = 'UPSTOX'")
            .contains("ORDER BY instrument_key LIMIT ?");
        assertThat(args.getValue()).containsExactly("", 10);
    }

    @Test
    void selectedHistoryBackfillInstrumentsAreActiveCanonicalUpstoxRowsOnly() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode()
            .put("instrument_key", "NSE_EQ|INE0000000001")
            .put("ticker", "ALPHA")
            .put("exchange", "NSE")
            .put("mic", "XNSE")
            .put("source_payload_json", "{}")
            .put("provider_ids_json", "{}");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        var instruments = store.loadActiveCanonicalInstrumentsByKeys(
            List.of("NSE_EQ|INE0000000001")
        );

        assertThat(instruments).hasSize(1);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("FROM investiq_instruments WHERE is_active = 1")
            .contains("identity_source = 'UPSTOX'")
            .contains("instrument_key IN (?)")
            .doesNotContain("LEGACY_GGHP");
        assertThat(args.getValue()).containsExactly("NSE_EQ|INE0000000001");
    }

    @Test
    void loadsOnlyLegacyMappingsWhoseDecodedKeysAndMetadataMatch() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String encodedLegacyKey = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(canonicalKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ObjectNode row = mapper.createObjectNode()
            .put("legacy_instrument_key", "XNSE|LEGACY_GGHP:" + encodedLegacyKey)
            .put("legacy_identity_source", "LEGACY_GGHP")
            .put("legacy_ticker", "SYNTHETIC")
            .put("legacy_exchange", "NSE")
            .put("legacy_mic", "XNSE")
            .put("legacy_trading_symbol", "SYNTHETIC")
            .put("legacy_isin", "INE000SYN0001")
            .put("legacy_provider_ids_json",
                "{\"legacy_gghp\":\"" + canonicalKey + "\"}")
            .put("canonical_instrument_key", canonicalKey)
            .put("canonical_identity_source", "UPSTOX")
            .put("canonical_ticker", "SYNTHETIC")
            .put("canonical_exchange", "NSE")
            .put("canonical_mic", "XNSE")
            .put("canonical_trading_symbol", "SYNTHETIC")
            .put("canonical_isin", "INE000SYN0001");
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        var mappings = store.loadVerifiedLegacyInstrumentMappings();

        assertThat(mappings).hasSize(1);
        assertThat(mappings.get(0).legacyInstrumentKey())
            .isEqualTo("XNSE|LEGACY_GGHP:" + encodedLegacyKey);
        assertThat(mappings.get(0).canonicalInstrumentKey()).isEqualTo(canonicalKey);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), anyList());
        assertThat(sql.getValue())
            .contains("json_extract(legacy.provider_ids_json, '$.legacy_gghp')")
            .contains("legacy.identity_source = 'LEGACY_GGHP'")
            .contains("canonical.identity_source = 'UPSTOX'");
    }

    @Test
    void oversizedHistoryRecordIsRejectedBeforeTursoWrite() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 32);
        MarketDataPipelineRecord record = new MarketDataPipelineRecord(
            "NSE_EQ|INE000000001",
            "NSE_EQ|INE000000001",
            "TEST",
            "NSE",
            "XNSE",
            mapper.createObjectNode().put("payload", "a".repeat(64)),
            Instant.now(),
            null,
            null
        );

        assertThatThrownBy(() -> store.upsert(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            "UPSTOX",
            List.of(record)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("byte limit");
        verify(turso, org.mockito.Mockito.never())
            .executeScheduledJobStatement(anyString(), anyList());
    }

    @Test
    void historyReadsAreBoundedToRequestedKeysAndParseStoredJson() throws Exception {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode();
        row.put("instrument_key", "NSE_EQ|INE000000001");
        row.put("candles_json", "[{\"trade_date\":\"2026-01-05\",\"close\":\"9.123456\"}]");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        var histories = store.loadHistories(
            "UPSTOX",
            List.of("NSE_EQ|INE000000001")
        );

        assertThat(histories.get("NSE_EQ|INE000000001").get(0).path("close").asText())
            .isEqualTo("9.123456");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("WHERE source = ? AND instrument_key IN (?)");
        assertThat(args.getValue()).containsExactly("UPSTOX", "NSE_EQ|INE000000001");
    }

    @Test
    void priorityInstrumentReadsAreRestrictedToRequestedCatalogKeys() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode row = mapper.createObjectNode()
            .put("instrument_key", "NSE_EQ|INE0000000001")
            .put("ticker", "ALPHA")
            .put("exchange", "NSE")
            .put("mic", "XNSE")
            .put("source_payload_json", "{}")
            .put("provider_ids_json", "{}")
            .put("instrument_catalog_status", "SUCCEEDED")
            .put("instrument_catalog_source_version", "UPSTOX_NSE_FO_MASTER_V1")
            .put("instrument_catalog_last_succeeded_at", "2026-01-06T12:00:00Z");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(row));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        assertThat(store.loadInstrumentsByKeys(List.of("NSE_EQ|INE0000000001")))
            .hasSize(1);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("FROM investiq_instruments WHERE is_active = 1")
            .contains("instrument_key IN (?)")
            .contains("instrument_catalog_last_succeeded_at");
        assertThat(args.getValue()).containsExactly("NSE_EQ|INE0000000001");
    }

    @Test
    void enrichmentFreshnessReadUsesSourceExpiryAndInvestiqTableOnly() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(
                mapper.createObjectNode().put("instrument_key", "NSE_EQ|ALPHA")
            ));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);

        assertThat(store.loadFreshEnrichmentKeys(
            "UPSTOX_OPTIONS",
            List.of("NSE_EQ|ALPHA"),
            Instant.parse("2026-01-06T12:00:00Z")
        )).containsExactly("NSE_EQ|ALPHA");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("SELECT DISTINCT instrument_key FROM investiq_equity_enrichment")
            .contains("source = ? AND expires_at > ?")
            .doesNotContain("equity_scanner_features", "equity_scanner_meta");
        assertThat(args.getValue()).containsExactly(
            "UPSTOX_OPTIONS",
            "2026-01-06T12:00:00Z",
            "NSE_EQ|ALPHA"
        );
    }

    @Test
    void unchangedEnrichmentPayloadStillRefreshesItsCacheExpiry() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(1));
        TursoMarketDataPipelineStore store =
            new TursoMarketDataPipelineStore(turso, mapper, 10, 1024);
        ObjectNode payload = mapper.createObjectNode().put("status", "OK");
        MarketDataPipelineRecord record = new MarketDataPipelineRecord(
            "NSE_EQ|ALPHA",
            "NSE_EQ|ALPHA",
            "ALPHA",
            "NSE",
            "XNSE",
            payload,
            Instant.parse("2026-01-06T12:00:00Z"),
            Instant.parse("2026-01-13T12:00:00Z"),
            "synthetic",
            "YAHOO_QUERY"
        );

        store.upsert(
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
            "YAHOO_QUERY",
            List.of(record)
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), anyList());
        assertThat(sql.getValue())
            .contains("INSERT INTO investiq_equity_enrichment")
            .contains("fetched_at IS NOT excluded.fetched_at")
            .contains("expires_at IS NOT excluded.expires_at")
            .doesNotContain("equity_scanner_features", "equity_scanner_meta", "gghp_");
    }
}
