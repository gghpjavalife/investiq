package com.investiq.intelligence.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

public record AiAnalysisRequest(
    @NotBlank @Size(max = 40) String analysisType,
    Map<String, Double> livePrices,
    List<@Size(max = 32) String> candidateTickers
) {
}
