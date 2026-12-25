package com.investiq.marketdata.service;

import java.time.Instant;

public record MarketDataInstrument(
    String instrumentKey,
    String ticker,
    String exchange,
    String mic,
    String sourcePayloadJson,
    String providerIdsJson,
    String instrumentCatalogStatus,
    String instrumentCatalogSourceVersion,
    Instant instrumentCatalogLastSucceededAt
) {
    public MarketDataInstrument(
        String instrumentKey,
        String ticker,
        String exchange,
        String mic,
        String sourcePayloadJson,
        String providerIdsJson
    ) {
        this(
            instrumentKey,
            ticker,
            exchange,
            mic,
            sourcePayloadJson,
            providerIdsJson,
            null,
            null,
            null
        );
    }
}
