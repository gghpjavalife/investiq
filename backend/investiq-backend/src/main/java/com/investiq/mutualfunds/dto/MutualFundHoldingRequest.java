package com.investiq.mutualfunds.dto;

import java.math.BigDecimal;

public record MutualFundHoldingRequest(
    String fund,
    String folio,
    String isin,
    BigDecimal units,
    BigDecimal averageNav,
    BigDecimal latestNav,
    String navDate
) {
}
