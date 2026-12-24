package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

public record MarketDataPipelineRecord(
    String key,
    String instrumentKey,
    String ticker,
    String exchange,
    String mic,
    JsonNode payload,
    Instant observedAt,
    Instant expiresAt,
    String sourceVersion,
    String sourceOverride
) {
    public MarketDataPipelineRecord(
        String key,
        String instrumentKey,
        String ticker,
        String exchange,
        String mic,
        JsonNode payload,
        Instant observedAt,
        Instant expiresAt,
        String sourceVersion
    ) {
        this(
            key,
            instrumentKey,
            ticker,
            exchange,
            mic,
            payload,
            observedAt,
            expiresAt,
            sourceVersion,
            null
        );
    }

    public MarketDataPipelineRecord {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("A source record key is required.");
        }
        if (payload == null || payload.isNull()) {
            throw new IllegalArgumentException("A source payload is required.");
        }
        if (sourceOverride != null && sourceOverride.isBlank()) {
            throw new IllegalArgumentException("A source override must not be blank.");
        }
    }
}
