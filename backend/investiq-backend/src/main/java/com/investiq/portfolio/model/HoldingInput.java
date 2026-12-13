package com.investiq.portfolio.model;

import java.math.BigDecimal;

public record HoldingInput(
    String symbol,
    String assetType,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice,
    String exchange,
    HoldingResearchEnrichment enrichment
) {
    public HoldingInput(
        String symbol,
        String assetType,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice,
        String exchange
    ) {
        this(symbol, assetType, quantity, averageCost, marketPrice, exchange, null);
    }

    public HoldingInput(
        String symbol,
        String assetType,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice
    ) {
        this(symbol, assetType, quantity, averageCost, marketPrice, null);
    }

    public HoldingInput(
        String symbol,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice
    ) {
        this(symbol, "Equity", quantity, averageCost, marketPrice, null);
    }
}
