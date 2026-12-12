package com.investiq.trading.dto;

import java.math.BigDecimal;

public record QuantityValidationRequest(
    BigDecimal holdingQuantity,
    BigDecimal quantity
) {
}
