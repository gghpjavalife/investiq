package com.investiq.portfolio.model;

import java.util.List;
import java.util.Map;

public record PublishedEquityScannerCatalog(
    String status,
    String batchId,
    String publishedAt,
    int totalSymbols,
    Map<String, Object> stats,
    List<PublishedEquityScannerListing> listings,
    String message
) {
    public static PublishedEquityScannerCatalog unavailable(String message) {
        return new PublishedEquityScannerCatalog(
            "UNAVAILABLE", null, null, 0, Map.of(), List.of(), message
        );
    }

    public static PublishedEquityScannerCatalog noSnapshot() {
        return new PublishedEquityScannerCatalog(
            "NO_SNAPSHOT", null, null, 0, Map.of(), List.of(),
            "The producer has not published an equity scanner snapshot yet."
        );
    }
}
