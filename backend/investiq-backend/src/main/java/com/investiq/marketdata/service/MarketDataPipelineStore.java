package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface MarketDataPipelineStore {
    String HISTORY_ATTESTATION_SOURCE = "INVESTIQ_CANONICAL_HISTORY_ATTESTATION";
    String TARGETED_EQUITY_QUOTES_SOURCE = "UPSTOX_TARGETED_QUOTES";

    record HistorySourceSummary(int recordCount, int candleCount) {
        public HistorySourceSummary {
            if (recordCount < 0 || candleCount < 0) {
                throw new IllegalArgumentException("History summary counts must not be negative.");
            }
        }
    }

    record HistoryRecord(
        String instrumentKey,
        JsonNode candles,
        int barCount,
        String contentHash,
        String sourceVersion,
        String lastSyncedDate
    ) { }

    default String loadCheckpointSourceVersion(
        String source,
        MarketDataPipelineDataset dataset
    ) {
        return null;
    }

    default String loadCheckpointStatus(
        String source,
        MarketDataPipelineDataset dataset
    ) {
        return null;
    }

    List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit);

    default List<MarketDataInstrument> loadCanonicalInstrumentsAfter(
        String cursor,
        int limit
    ) {
        throw new UnsupportedOperationException(
            "The configured store must enforce canonical Upstox instrument selection."
        );
    }

    default List<LegacyInstrumentIdentityMapping> loadVerifiedLegacyInstrumentMappings() {
        return List.of();
    }

    default List<MarketDataInstrument> loadInstrumentsByKeys(List<String> instrumentKeys) {
        if (instrumentKeys == null || instrumentKeys.isEmpty()) {
            return List.of();
        }
        Set<String> requested = Set.copyOf(instrumentKeys);
        Map<String, MarketDataInstrument> found = new java.util.LinkedHashMap<>();
        String cursor = "";
        while (found.size() < requested.size()) {
            List<MarketDataInstrument> page = loadInstrumentsAfter(cursor, 500);
            if (page.isEmpty()) {
                break;
            }
            for (MarketDataInstrument instrument : page) {
                if (requested.contains(instrument.instrumentKey())) {
                    found.put(instrument.instrumentKey(), instrument);
                }
            }
            cursor = page.get(page.size() - 1).instrumentKey();
            if (page.size() < 500) {
                break;
            }
        }
        return List.copyOf(found.values());
    }

    default List<MarketDataInstrument> loadActiveCanonicalInstrumentsByKeys(
        List<String> instrumentKeys
    ) {
        throw new UnsupportedOperationException(
            "The configured store must enforce active canonical Upstox identity selection."
        );
    }

    default Set<String> loadFreshEnrichmentKeys(
        String source,
        List<String> instrumentKeys,
        Instant now
    ) {
        return Set.of();
    }

    JsonNode loadCheckpoint(String source, MarketDataPipelineDataset dataset);

    Map<String, JsonNode> loadHistories(String source, List<String> instrumentKeys);

    default List<HistoryRecord> loadHistoryRecords(
        String source,
        List<String> instrumentKeys
    ) {
        throw new UnsupportedOperationException(
            "The configured store must load persisted history integrity metadata."
        );
    }

    default void invalidateHistoryAttestation() {
        throw new UnsupportedOperationException(
            "The configured store must invalidate history attestations before history writes."
        );
    }

    HistorySourceSummary summarizeHistorySource(String source);

    int upsert(
        MarketDataPipelineDataset dataset,
        String source,
        List<MarketDataPipelineRecord> records
    );

    default void markYahooMappingUnavailable(
        String instrumentKey,
        String reason,
        Instant catalogLastSucceededAt
    ) {
    }

    default void clearYahooMappingUnavailableMarkers() {
    }

    default void markHistoryInsufficient(
        String instrumentKey,
        int validBarCount,
        int requiredBarCount
    ) {
    }

    default void clearInsufficientHistoryMarkers() {
    }

    default void markProviderMappingUnavailable(String instrumentKey) {
    }

    default void markNoHistoryAvailable(
        String instrumentKey,
        int validBarCount
    ) {
    }

    void saveCheckpoint(
        String source,
        MarketDataPipelineDataset dataset,
        String status,
        JsonNode checkpoint,
        String sourceVersion,
        String contentHash
    );
}
