package com.investiq.notifications.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public record MarketExitEvaluationRequest(
    @NotBlank String ticker,
    @Positive BigDecimal previousHighWater,
    @NotNull @Positive BigDecimal lastTradedPrice,
    @NotNull @Positive BigDecimal dailyAtr
) {
}
