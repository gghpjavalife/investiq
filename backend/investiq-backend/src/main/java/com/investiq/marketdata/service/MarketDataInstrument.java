package com.investiq.marketdata.service;

public record MarketDataInstrument(
    String instrumentKey,
    String ticker,
    String exchange,
    String mic,
    String sourcePayloadJson,
    String providerIdsJson
) {
}
