package com.investiq.portfolio.model;

import com.fasterxml.jackson.databind.JsonNode;

public record CachedEquityThesis(JsonNode thesis, long createdAtEpochSeconds) {
}
