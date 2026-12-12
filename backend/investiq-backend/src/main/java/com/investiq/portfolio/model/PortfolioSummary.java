package com.investiq.portfolio.model;

import java.math.BigDecimal;
import java.util.List;

public record PortfolioSummary(
    BigDecimal grossExposure,
    BigDecimal netMarketValue,
    BigDecimal investedValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    List<CalculatedHolding> holdings
) {
}
