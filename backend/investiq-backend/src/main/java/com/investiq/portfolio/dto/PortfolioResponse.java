package com.investiq.portfolio.dto;

import java.math.BigDecimal;
import java.util.List;

public record PortfolioResponse(
    BigDecimal grossExposure,
    BigDecimal netMarketValue,
    BigDecimal investedValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    List<CalculatedHoldingResponse> holdings
) {
}
