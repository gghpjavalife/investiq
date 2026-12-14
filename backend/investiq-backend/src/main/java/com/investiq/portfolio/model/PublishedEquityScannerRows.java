package com.investiq.portfolio.model;

import java.util.List;

public record PublishedEquityScannerRows(
    String status,
    String batchId,
    List<PublishedEquityScannerRow> rows,
    String message
) {
    public static PublishedEquityScannerRows unavailable(String message) {
        return new PublishedEquityScannerRows("UNAVAILABLE", null, List.of(), message);
    }

    public static PublishedEquityScannerRows noSnapshot() {
        return new PublishedEquityScannerRows(
            "NO_SNAPSHOT", null, List.of(),
            "The producer has not published an equity scanner snapshot yet."
        );
    }
}
