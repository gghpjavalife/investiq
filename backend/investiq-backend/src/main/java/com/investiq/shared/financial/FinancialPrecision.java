package com.investiq.shared.financial;

import java.math.RoundingMode;

public final class FinancialPrecision {
    public static final int FINANCIAL_SCALE = 8;
    public static final RoundingMode FINANCIAL_ROUNDING = RoundingMode.HALF_UP;

    private FinancialPrecision() {
    }
}
