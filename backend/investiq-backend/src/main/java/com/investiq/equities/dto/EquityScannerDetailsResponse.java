package com.investiq.equities.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.portfolio.model.PublishedEquityScannerRow;

public record EquityScannerDetailsResponse(
    String publicationId,
    String dataFreshnessAt,
    String cacheStatus,
    PublishedEquityScannerRow row,
    JsonNode sourceRecords
) {
}
