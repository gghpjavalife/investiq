package com.investiq.equities.dto;

import com.investiq.portfolio.model.PublishedEquityScannerRow;
import java.util.List;

public record EquitySummaryPageResponse(
    String status,
    String universe,
    String publicationId,
    String publishedAt,
    String dataFreshnessAt,
    long total,
    int page,
    int size,
    String cacheStatus,
    List<PublishedEquityScannerRow> rows
) {
}
