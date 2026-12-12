package com.investiq.risk.dto;

import java.math.BigDecimal;

public record RiskApprovedTradeResponse(
    String ticker,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal confidenceScore,
    String sector,
    int quantity
) {
}
