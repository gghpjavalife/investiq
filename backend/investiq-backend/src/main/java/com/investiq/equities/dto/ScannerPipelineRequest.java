package com.investiq.equities.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

public record ScannerPipelineRequest(
    @NotNull List<@Valid ScannerRowRequest> universe,
    @NotNull Map<String, Map<String, Object>> quotes,
    @NotNull Map<String, Map<String, Object>> features,
    @NotNull Map<String, Map<String, Object>> fundamentals,
    @NotNull Map<String, Map<String, Object>> enrichment,
    @NotNull Map<String, Map<String, Object>> theses
) {
}
