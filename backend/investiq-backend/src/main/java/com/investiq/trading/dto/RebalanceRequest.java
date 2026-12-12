package com.investiq.trading.dto;

import java.math.BigDecimal;

public record RebalanceRequest(
    String action,
    Integer holdingQuantity,
    BigDecimal price,
    BigDecimal perAddBudget
) {
}
