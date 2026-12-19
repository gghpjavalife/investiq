package com.investiq.portfolio.model;

import java.util.Map;

public record HoldingResearchDetails(
    Map<String, Object> features,
    Map<String, Object> fundamentals,
    Map<String, Object> stage3Enrichment
) {
}
