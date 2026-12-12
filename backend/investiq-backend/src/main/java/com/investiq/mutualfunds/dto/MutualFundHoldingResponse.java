package com.investiq.mutualfunds.dto;

import java.math.BigDecimal;

public record MutualFundHoldingResponse(
    String fund,
    String folio,
    String isin,
    BigDecimal units,
    BigDecimal averageNav,
    BigDecimal latestNav,
    String navDate,
    BigDecimal investedValue,
    BigDecimal currentValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage
) {
}
