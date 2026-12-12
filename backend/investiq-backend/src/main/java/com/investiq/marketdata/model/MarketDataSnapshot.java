package com.investiq.marketdata.model;

public record MarketDataSnapshot<T>(
    T data,
    MarketDataMetadata metadata
) {
}
