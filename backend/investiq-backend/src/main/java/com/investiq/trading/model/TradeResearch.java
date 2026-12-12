package com.investiq.trading.model;

import java.math.BigDecimal;

public record TradeResearch(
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
