package com.investiq.intelligence.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record EquityThesisRequest(
    @NotBlank @Size(max = 160) String instrumentKey,
    @NotBlank @Size(max = 80) String configurationId,
    @NotBlank @Size(max = 32) String providerId,
    @Size(max = 200) String model
) {
}
