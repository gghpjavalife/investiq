package com.investiq.portfolio.dto;

import java.math.BigDecimal;

public record CalculatedHoldingResponse(
    String symbol,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice,
    BigDecimal marketValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    BigDecimal allocationPercentage
) {
}
