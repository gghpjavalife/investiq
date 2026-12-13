package com.investiq.portfolio.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;

public record HoldingRequest(
    @NotBlank String symbol,
    @Pattern(regexp = "Equity|Trading|Mutual fund") String assetType,
    @NotNull @Digits(integer = 18, fraction = 8) BigDecimal quantity,
    @NotNull @Digits(integer = 18, fraction = 8) BigDecimal averageCost,
    @NotNull @Digits(integer = 18, fraction = 8) @DecimalMin("0.0") BigDecimal marketPrice,
    String exchange,
    HoldingResearchRequest enrichment
) {
}
