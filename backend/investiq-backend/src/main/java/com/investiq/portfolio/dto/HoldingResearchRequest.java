package com.investiq.portfolio.dto;

import java.math.BigDecimal;

public record HoldingResearchRequest(
    String instrumentKey,
    String action,
    BigDecimal dailyChangePercentage,
    BigDecimal oneMonthChangePercentage,
    BigDecimal threeMonthChangePercentage,
    String horizon,
    Integer positiveChecks,
    String gateReason,
    String aiReview,
    Boolean fno,
    String researchBatchId,
    String researchPublishedAt,
    String researchUpdatedAt,
    Double relativeVolume,
    String researchStatus,
    String enrichmentJson
) {
}
