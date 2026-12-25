package com.investiq.marketdata.service;

import java.util.List;

public final class ProviderMappingUnavailableException extends RuntimeException {
    private final String instrumentKey;
    private final List<String> instrumentKeys;
    private final List<MarketDataPipelineRecord> completedRecords;

    public ProviderMappingUnavailableException(String instrumentKey) {
        super("No valid provider instrument key is available for " + instrumentKey + ".");
        this.instrumentKey = instrumentKey;
        this.instrumentKeys = List.of(instrumentKey);
        this.completedRecords = List.of();
    }

    public ProviderMappingUnavailableException(
        List<String> instrumentKeys,
        List<MarketDataPipelineRecord> completedRecords
    ) {
        super("No valid provider instrument keys are available.");
        this.instrumentKey = instrumentKeys.isEmpty() ? "" : instrumentKeys.get(0);
        this.instrumentKeys = List.copyOf(instrumentKeys);
        this.completedRecords = List.copyOf(completedRecords);
    }

    public String instrumentKey() {
        return instrumentKey;
    }

    public List<String> instrumentKeys() {
        return instrumentKeys;
    }

    public List<MarketDataPipelineRecord> completedRecords() {
        return completedRecords;
    }
}
