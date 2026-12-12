package com.investiq.intelligence.dto;

import java.time.Instant;
import java.util.List;

public record IntelligenceResponse(
    IntelligenceAnalysis result,
    String provider,
    String model,
    Instant analyzedAt,
    List<String> validationWarnings
) {
}
