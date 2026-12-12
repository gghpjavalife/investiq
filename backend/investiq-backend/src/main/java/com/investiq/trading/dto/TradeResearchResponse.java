package com.investiq.trading.dto;

import java.math.BigDecimal;

public record TradeResearchResponse(
    String ticker,
    BigDecimal currentPrice,
    BigDecimal entryPrice,
    BigDecimal targetPrice,
    BigDecimal stopLoss,
    BigDecimal riskRewardRatio,
    BigDecimal confidenceScore,
    String holdingPeriod,
    int quantity,
    boolean valid
) {
}
