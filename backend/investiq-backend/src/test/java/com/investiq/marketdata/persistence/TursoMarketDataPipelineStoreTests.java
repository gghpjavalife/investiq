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
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TursoMarketDataPipelineStoreTests {
    private final ObjectMapper mapper = new ObjectMapper();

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
}
