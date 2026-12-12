package com.investiq.trading.dto;

import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;

public record TradeResearchRequest(
    @NotBlank String ticker,
    BigDecimal currentPrice,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal stopLoss,
    BigDecimal suppliedRiskRewardRatio,
    BigDecimal confidenceScore,
    String holdingPeriod,
    BigDecimal allocatableCash
) {
}
