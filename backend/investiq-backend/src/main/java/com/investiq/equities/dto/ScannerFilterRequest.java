package com.investiq.equities.dto;

public record ScannerFilterRequest(
    Double minimumPrice,
    Double maximumPrice,
    Double minimumRsi,
    Double maximumRsi,
    Double minimumAverageVolume,
    Boolean requireAboveSma50,
    Double minimumRelativeVolume,
    Double minimumAtrPct
) {
}
