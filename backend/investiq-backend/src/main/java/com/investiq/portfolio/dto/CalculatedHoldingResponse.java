package com.investiq.portfolio.dto;

import java.math.BigDecimal;
import com.investiq.portfolio.model.HoldingResearchEnrichment;

public record CalculatedHoldingResponse(
    String symbol,
    BigDecimal quantity,
    BigDecimal averageCost,
    BigDecimal marketPrice,
    BigDecimal marketValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    BigDecimal allocationPercentage,
    String exchange,
    String action,
    BigDecimal dailyChangePercentage,
    BigDecimal oneMonthChangePercentage,
    BigDecimal threeMonthChangePercentage,
    String horizon,
    Integer positiveChecks,
    String gateReason,
    String aiReview,
    Boolean fno,
    String instrumentKey,
    String researchStatus,
    String researchBatchId,
    String researchPublishedAt,
    String researchUpdatedAt,
    Double relativeVolume,
    HoldingResearchEnrichment enrichment
) {
}
