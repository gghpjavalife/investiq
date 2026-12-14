package com.investiq.intelligence.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

public record EquityThesisBatchResponse(
    List<Result> results,
    List<Failure> failures,
    int total,
    int completed
) {
    public record Result(
        String instrumentKey,
        String cacheSource,
        Instant createdAt,
        String cacheWarning,
        JsonNode thesis
    ) {
    }

    public record Failure(String instrumentKey, String message) {
    }
}
