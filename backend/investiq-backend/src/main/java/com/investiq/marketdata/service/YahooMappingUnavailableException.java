package com.investiq.marketdata.service;

import java.util.List;

public final class YahooMappingUnavailableException extends RuntimeException {
    private final List<String> instrumentKeys;
    private final List<MarketDataPipelineRecord> completedRecords;

    public YahooMappingUnavailableException(
        List<String> instrumentKeys,
        String reason,
        List<MarketDataPipelineRecord> completedRecords
    ) {
        super(reason);
        this.instrumentKeys = List.copyOf(instrumentKeys);
        this.completedRecords = List.copyOf(completedRecords);
    }

    public List<String> instrumentKeys() {
        return instrumentKeys;
    }

    public List<MarketDataPipelineRecord> completedRecords() {
        return completedRecords;
    }
}
