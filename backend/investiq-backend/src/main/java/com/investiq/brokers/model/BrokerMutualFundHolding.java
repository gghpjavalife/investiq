package com.investiq.brokers.model;

import java.math.BigDecimal;

public record BrokerMutualFundHolding(
    String instrumentKey,
    String folio,
    String fund,
    BigDecimal quantity,
    BigDecimal averagePrice,
    BigDecimal lastPrice,
    String lastPriceDate,
    BigDecimal pnl,
    BigDecimal pledgedQuantity,
    BigDecimal investedValue,
    BigDecimal marketValue,
    BigDecimal returnPercentage,
    BigDecimal allocationPercentage
) {
    public BrokerMutualFundHolding withValuation(
        BigDecimal investedValue,
        BigDecimal marketValue,
        BigDecimal returnPercentage,
        BigDecimal allocationPercentage
    ) {
        return new BrokerMutualFundHolding(
            instrumentKey,
            folio,
            fund,
            quantity,
            averagePrice,
            lastPrice,
            lastPriceDate,
            pnl,
            pledgedQuantity,
            investedValue,
            marketValue,
            returnPercentage,
            allocationPercentage
        );
    }
}
