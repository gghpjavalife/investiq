package com.investiq.intelligence.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record PortfolioThesisRequest(
    String configurationId,
    String providerId,
    String model,
    char[] apiKey,
    JsonNode portfolioPayload
) {
}
