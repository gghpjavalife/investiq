package com.investiq.equities.model;

public record ScannerFilters(
    double minimumPrice,
    double maximumPrice,
    double minimumRsi,
    double maximumRsi,
    double minimumAverageVolume,
    boolean requireAboveSma50,
    double minimumRelativeVolume,
    double minimumAtrPct
) {
    public static ScannerFilters openDefaults() {
        return new ScannerFilters(
            0.0,
            1_000_000.0,
            0.0,
            100.0,
            0.0,
            false,
            0.0,
            0.0
        );
    }
}
