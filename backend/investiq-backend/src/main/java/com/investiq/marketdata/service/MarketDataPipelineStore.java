package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

public interface MarketDataPipelineStore {
    List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit);

    JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset);

    Map<String, JsonNode> loadHistories(String source, List<String> instrumentKeys);

    int upsert(
        MarketDataPipelineDataset dataset,
        String source,
        List<MarketDataPipelineRecord> records
    );

    void saveCheckpoint(
        String source,
        MarketDataPipelineDataset dataset,
        String status,
        JsonNode checkpoint,
        String sourceVersion,
        String contentHash
    );
}
