package com.investiq.equities.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.util.List;

public record ScannerSnapshotRowsRequest(
    @NotNull
    @Size(min = 1, max = 10_000)
    List<@NotBlank @Size(max = 160) String> instrumentKeys,
    @Valid JevEligibilitySettingsRequest jevSettings
) {
}
