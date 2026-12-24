package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerMutualFundHolding;
import com.investiq.shared.financial.FinancialPrecision;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class BrokerMutualFundValuationService {
    private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);
    private static final int SCALE = FinancialPrecision.FINANCIAL_SCALE;
    private static final RoundingMode ROUNDING = FinancialPrecision.FINANCIAL_ROUNDING;

    public List<BrokerMutualFundHolding> value(List<BrokerMutualFundHolding> holdings) {
        if (holdings == null || holdings.isEmpty()) {
            return List.of();
        }

        List<BrokerMutualFundHolding> valued = holdings.stream()
            .map(holding -> {
                BigDecimal investedValue = multiply(
                    holding.quantity(),
                    holding.averagePrice()
                );
                BigDecimal marketValue = multiply(
                    holding.quantity(),
                    holding.lastPrice()
                );
                BigDecimal returnPercentage = investedValue == null
                    || investedValue.signum() == 0
                    || holding.pnl() == null
                    ? null
                    : percentage(holding.pnl(), investedValue);
                return holding.withValuation(
                    investedValue,
                    marketValue,
                    returnPercentage,
                    null
                );
            })
            .toList();

        return valued;
    }

    public List<BrokerMutualFundHolding> allocate(
        List<BrokerMutualFundHolding> holdings,
        BigDecimal totalPortfolioMarketValue
    ) {
        BigDecimal denominator = totalPortfolioMarketValue == null
            ? BigDecimal.ZERO
            : totalPortfolioMarketValue;
        return holdings.stream()
            .map(holding -> holding.withValuation(
                holding.investedValue(),
                holding.marketValue(),
                holding.returnPercentage(),
                denominator.signum() == 0 || holding.marketValue() == null
                    ? null
                    : percentage(holding.marketValue(), denominator)
            ))
            .toList();
    }

    private BigDecimal multiply(BigDecimal left, BigDecimal right) {
        return left == null || right == null
            ? null
            : left.multiply(right).setScale(SCALE, ROUNDING);
    }

    private BigDecimal percentage(BigDecimal numerator, BigDecimal denominator) {
        return numerator.multiply(ONE_HUNDRED).divide(denominator, SCALE, ROUNDING);
    }
}
