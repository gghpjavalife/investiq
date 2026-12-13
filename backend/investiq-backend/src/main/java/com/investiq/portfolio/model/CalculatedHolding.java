package com.investiq.portfolio.model;

import java.math.BigDecimal;

public record CalculatedHolding(
    String symbol,
    String assetType,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice,
    BigDecimal marketValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    BigDecimal allocationPercentage
) {
    public CalculatedHolding withAllocation(BigDecimal allocation) {
        return new CalculatedHolding(
            symbol,
            assetType,
            quantity,
            averageCost,
            marketPrice,
            marketValue,
            profitLoss,
            returnPercentage,
            allocation
        );
    }
}
