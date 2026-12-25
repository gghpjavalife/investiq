package com.investiq.marketdata.service;

import java.util.List;

public final class NoHistoryAvailableException extends RuntimeException {
    private final String instrumentKey;
    private final List<MarketDataPipelineRecord> completedRecords;

    public NoHistoryAvailableException(
        String instrumentKey,
        List<MarketDataPipelineRecord> completedRecords
    ) {
        super("No history is available for " + instrumentKey + ".");
        this.instrumentKey = instrumentKey;
        this.completedRecords = List.copyOf(completedRecords);
    }

    public String instrumentKey() {
        return instrumentKey;
    }

    public List<MarketDataPipelineRecord> completedRecords() {
        return completedRecords;
    }
}
