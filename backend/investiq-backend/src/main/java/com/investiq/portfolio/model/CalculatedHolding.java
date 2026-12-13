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
    BigDecimal allocationPercentage,
    String exchange,
    HoldingResearchEnrichment enrichment
) {
    public CalculatedHolding(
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
        this(
            symbol,
            assetType,
            quantity,
            averageCost,
            marketPrice,
            marketValue,
            profitLoss,
            returnPercentage,
            allocationPercentage,
            null,
            null
        );
    }

    public CalculatedHolding(
        String symbol,
        String assetType,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice,
        BigDecimal marketValue,
        BigDecimal profitLoss,
        BigDecimal returnPercentage,
        BigDecimal allocationPercentage,
        String exchange
    ) {
        this(
            symbol,
            assetType,
            quantity,
            averageCost,
            marketPrice,
            marketValue,
            profitLoss,
            returnPercentage,
            allocationPercentage,
            exchange,
            null
        );
    }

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
            allocation,
            exchange,
            enrichment
        );
    }
}
