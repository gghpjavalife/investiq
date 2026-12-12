package com.investiq.portfolio.model;

import java.math.BigDecimal;

public record HoldingInput(
    String symbol,
    String assetType,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice
) {
    public HoldingInput(
        String symbol,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice
    ) {
        this(symbol, "Equity", quantity, averageCost, marketPrice);
    }
}
