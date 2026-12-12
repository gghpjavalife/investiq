package com.investiq.risk.model;

import java.math.BigDecimal;

public record MarketExitAssessment(
    BigDecimal highWaterPrice,
    BigDecimal riskBoundary,
    boolean alertTriggered
) {
}
