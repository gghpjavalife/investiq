package com.investiq.marketdata.model;

import java.math.BigDecimal;
import java.time.LocalDate;

public record OhlcvBar(
    LocalDate tradeDate,
    BigDecimal open,
    BigDecimal high,
    BigDecimal low,
    BigDecimal close,
    BigDecimal volume
) {
}
