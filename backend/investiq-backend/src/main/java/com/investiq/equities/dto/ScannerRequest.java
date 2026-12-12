package com.investiq.equities.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record ScannerRequest(
    ScannerFilterRequest filters,
    @NotNull List<@Valid ScannerRowRequest> rows
) {
}
