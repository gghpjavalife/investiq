package com.investiq.portfolio.model;

import java.math.BigDecimal;

public record NormalizedHolding(
    String symbol,
    String assetType,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice,
    String exchange,
    HoldingResearchEnrichment enrichment
) {
    public NormalizedHolding(
        String symbol,
        String assetType,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice,
        String exchange
    ) {
        this(symbol, assetType, quantity, averageCost, marketPrice, exchange, null);
    }
}
