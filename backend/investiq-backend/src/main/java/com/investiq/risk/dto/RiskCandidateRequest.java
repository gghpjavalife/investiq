package com.investiq.risk.dto;

import java.math.BigDecimal;

public record RiskCandidateRequest(
    String ticker,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal confidenceScore,
    String sector
) {
}
