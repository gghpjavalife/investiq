package com.investiq.intelligence.dto;

import java.util.List;
import java.util.Map;

public record AiProviderRequest(
    String analysisType,
    Map<String, Double> livePrices,
    List<String> candidateTickers
) {
}
