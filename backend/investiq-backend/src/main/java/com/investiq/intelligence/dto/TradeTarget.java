package com.investiq.intelligence.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record TradeTarget(
    @JsonProperty("Ticker") String ticker,
    @JsonProperty("Current_Price") double currentPrice,
    @JsonProperty("Entry_Price") double entryPrice,
    @JsonProperty("Target_Price") double targetPrice,
    @JsonProperty("Stop_Loss") double stopLoss,
    @JsonProperty("Risk_Reward_Ratio") double riskRewardRatio,
    @JsonProperty("Holding_Period") String holdingPeriod,
    @JsonProperty("Entry_Rationale") String entryRationale,
    @JsonProperty("Risk_Rationale") String riskRationale,
    @JsonProperty("Confidence_Score") double confidenceScore,
    @JsonProperty("Reasoning") String reasoning,
    @JsonProperty("Sector") String sector
) {
}
