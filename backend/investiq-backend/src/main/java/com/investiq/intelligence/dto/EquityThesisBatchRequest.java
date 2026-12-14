package com.investiq.intelligence.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record EquityThesisBatchRequest(
    @NotEmpty @Size(max = 10_000)
    List<@NotBlank @Size(max = 160) String> instrumentKeys,
    @NotEmpty @Size(max = 10_000)
    List<@NotBlank @Size(max = 160) String> requestedInstrumentKeys,
    @NotBlank @Size(max = 80) String configurationId,
    @NotBlank @Size(max = 32) String providerId,
    @Size(max = 200) String model
) {
}
