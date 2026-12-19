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
    String enrichmentJson,
    String researchStatus,
    HoldingResearchDetails details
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
        Boolean fno,
        String researchBatchId,
        String researchPublishedAt,
        String researchUpdatedAt,
        Double relativeVolume,
        String enrichmentJson,
        String researchStatus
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
            researchBatchId,
            researchPublishedAt,
            researchUpdatedAt,
            relativeVolume,
            enrichmentJson,
            researchStatus,
            null
        );
    }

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
            null,
            "NOT_RATED",
            null
        );
    }

    public static HoldingResearchEnrichment unavailable() {
        return new HoldingResearchEnrichment(
            null, "NOT RATED", null, null, null, "—",
            null, "Research unavailable", "—", null,
            null, null, null, null, null,
            "NOT_RATED", null
        );
    }

    public static HoldingResearchEnrichment noRecord() {
        return new HoldingResearchEnrichment(
            null, null, null, null, null, null,
            null, "No research record", "—", null,
            null, null, null, null, null,
            "NO_RECORD", null
        );
    }

    public static HoldingResearchEnrichment lookupFailed() {
        return new HoldingResearchEnrichment(
            null, null, null, null, null, null,
            null, "Research lookup failed", "—", null,
            null, null, null, null, null,
            "LOOKUP_FAILED", null
        );
    }
}
