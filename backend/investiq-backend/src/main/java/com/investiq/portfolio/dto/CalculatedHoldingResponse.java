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
    BigDecimal allocationPercentage,
    String action,
    BigDecimal dailyChangePercentage,
    BigDecimal oneMonthChangePercentage,
    BigDecimal threeMonthChangePercentage,
    String horizon,
    Integer positiveChecks,
    String gateReason,
    String aiReview,
    Boolean fno,
    String instrumentKey
) {
}
