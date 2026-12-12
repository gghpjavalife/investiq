package com.investiq.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.portfolio.service.PortfolioCalculationService;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PortfolioCalculationServiceTests {
    private final PortfolioCalculationService service =
        new PortfolioCalculationService();

    @Test
    void calculatesSignedPositionsAndAllocation() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput("ZZZ", new BigDecimal("10"), new BigDecimal("100"), new BigDecimal("120")),
            new HoldingInput("AAA", new BigDecimal("-5"), new BigDecimal("50"), new BigDecimal("40"))
        ));

        assertThat(summary.grossExposure()).isEqualByComparingTo("1400");
        assertThat(summary.netMarketValue()).isEqualByComparingTo("1400");
        assertThat(summary.profitLoss()).isEqualByComparingTo("250");
        assertThat(summary.returnPercentage()).isEqualByComparingTo("20");
        assertThat(summary.holdings())
            .extracting(holding -> holding.symbol())
            .containsExactly("ZZZ", "AAA");
    }

    @Test
    void normalizesMissingNumericValuesToZero() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput("MISSING", null, null, null)
        ));

        assertThat(summary.grossExposure()).isEqualByComparingTo("0");
        assertThat(summary.holdings().getFirst().profitLoss())
            .isEqualByComparingTo("0");
    }

    @Test
    void preservesPythonDecimalPrecisionWithoutTwoDecimalRounding() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput("ROUND", new BigDecimal("1"), new BigDecimal("1.005"), new BigDecimal("1.015"))
        ));

        assertThat(summary.holdings().getFirst().profitLoss())
            .isEqualByComparingTo("0.010");
        assertThat(summary.holdings().getFirst().averageCost())
            .isEqualByComparingTo("1.005");
    }

    @Test
    void matchesPythonAllocationFixtureForShortAndMutualFund() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput("Equity", "Equity", new BigDecimal("2"), new BigDecimal("100"), new BigDecimal("120")),
            new HoldingInput("Trading", "Trading", new BigDecimal("-1"), new BigDecimal("50"), new BigDecimal("40")),
            new HoldingInput("Fund", "Mutual fund", new BigDecimal("3"), new BigDecimal("10"), new BigDecimal("12"))
        ));

        assertThat(summary.grossExposure()).isEqualByComparingTo("316");
        assertThat(summary.investedValue()).isEqualByComparingTo("280");
        assertThat(summary.profitLoss()).isEqualByComparingTo("56");
    }
}
