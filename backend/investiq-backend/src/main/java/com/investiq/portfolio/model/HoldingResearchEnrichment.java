package com.investiq.portfolio.model;

import java.math.BigDecimal;

public record HoldingResearchEnrichment(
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
    String enrichmentJson
) {
    public HoldingResearchEnrichment(
        String instrumentKey,
        String action,
        BigDecimal dailyChangePercentage,
        BigDecimal oneMonthChangePercentage,
        BigDecimal threeMonthChangePercentage,
        String horizon,
        Integer positiveChecks,
        String gateReason,
        String aiReview,
        Boolean fno
    ) {
        this(
            instrumentKey,
            action,
            dailyChangePercentage,
            oneMonthChangePercentage,
            threeMonthChangePercentage,
            horizon,
            positiveChecks,
            gateReason,
            aiReview,
            fno,
            null,
            null,
            null,
            null,
            null
        );
    }

    public static HoldingResearchEnrichment unavailable() {
        return new HoldingResearchEnrichment(
            null, "NOT RATED", null, null, null, "—",
            null, "Research unavailable", "—", null,
            null, null, null, null, null
        );
    }
}
