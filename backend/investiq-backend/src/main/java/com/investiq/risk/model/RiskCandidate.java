package com.investiq.risk.model;

import java.math.BigDecimal;

public record RiskCandidate(
    String ticker,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal confidenceScore,
    String sector
) {
}
