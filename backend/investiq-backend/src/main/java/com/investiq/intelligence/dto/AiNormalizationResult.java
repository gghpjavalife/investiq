package com.investiq.intelligence.dto;

public record AiNormalizationResult(
    IntelligenceAnalysis analysis,
    int rejectedTargetCount
) {
}
