package com.investiq.risk.model;

import java.math.BigDecimal;

public record ApprovedTrade(
    String ticker,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal confidenceScore,
    String sector,
    int quantity
) {
}
