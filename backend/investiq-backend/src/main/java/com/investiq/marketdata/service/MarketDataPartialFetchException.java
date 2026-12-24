package com.investiq.marketdata.service;

import java.util.List;

public final class MarketDataPartialFetchException extends RuntimeException {
    private final List<MarketDataPipelineRecord> completedRecords;
    private final String failedInstrumentKey;

    public MarketDataPartialFetchException(
        String failedInstrumentKey,
        List<MarketDataPipelineRecord> completedRecords,
        RuntimeException cause
    ) {
        super("Provider synchronization failed for instrument "
            + failedInstrumentKey + ".", cause);
        if (failedInstrumentKey == null || failedInstrumentKey.isBlank()) {
            throw new IllegalArgumentException("A failed instrument key is required.");
        }
        this.failedInstrumentKey = failedInstrumentKey;
        this.completedRecords = List.copyOf(completedRecords);
    }

    public List<MarketDataPipelineRecord> completedRecords() {
        return completedRecords;
    }

    public String failedInstrumentKey() {
        return failedInstrumentKey;
    }
}
