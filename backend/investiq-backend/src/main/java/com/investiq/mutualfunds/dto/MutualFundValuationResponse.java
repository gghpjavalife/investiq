package com.investiq.mutualfunds.dto;

import java.math.BigDecimal;
import java.util.List;

public record MutualFundValuationResponse(
    BigDecimal investedValue,
    BigDecimal currentValue,
    BigDecimal profitLoss,
    BigDecimal returnPercentage,
    List<MutualFundHoldingResponse> holdings
) {
    public MutualFundValuationResponse {
        holdings = holdings == null ? List.of() : List.copyOf(holdings);
    }
}
