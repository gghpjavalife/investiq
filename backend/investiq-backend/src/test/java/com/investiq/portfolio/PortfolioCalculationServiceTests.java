package com.investiq.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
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
    void roundsPositiveAndNegativeHalfwayValuesAtEightDecimalPlaces() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput(
                "LONG",
                "Equity",
                BigDecimal.ONE,
                BigDecimal.ZERO,
                new BigDecimal("0.000000005")
            ),
            new HoldingInput(
                "SHORT",
                "Trading",
                BigDecimal.ONE.negate(),
                BigDecimal.ZERO,
                new BigDecimal("0.000000005")
            )
        ));

        assertThat(summary.grossExposure()).isEqualByComparingTo("0.00000002");
        assertThat(summary.holdings().get(0).profitLoss())
            .isEqualByComparingTo("0.00000001");
        assertThat(summary.holdings().get(1).profitLoss())
            .isEqualByComparingTo("-0.00000001");
        assertThat(summary.holdings().get(0).marketValue().scale()).isEqualTo(8);
        assertThat(summary.returnPercentage()).isEqualByComparingTo("0.00000000");
    }

    @Test
    void calculatesRepeatingPercentagesWithoutIntermediateTruncation() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput(
                "THIRD",
                "Equity",
                BigDecimal.ONE,
                new BigDecimal("3"),
                new BigDecimal("4")
            )
        ));

        assertThat(summary.holdings().getFirst().returnPercentage())
            .isEqualByComparingTo("33.33333333");
        assertThat(summary.returnPercentage()).isEqualByComparingTo("33.33333333");
    }

    @Test
    void emptyAndMissingPortfolioInputsReturnZeroValuation() {
        assertThat(service.calculate(null).holdings()).isEmpty();
        assertThat(service.calculate(List.of()).grossExposure())
            .isEqualByComparingTo("0");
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

    @Test
    void preservesExchangeMetadataWithoutChangingHoldingValuation() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput(
                "ABC",
                "Equity",
                BigDecimal.ONE,
                new BigDecimal("100"),
                new BigDecimal("120"),
                "NSE"
            )
        ));

        assertThat(summary.grossExposure()).isEqualByComparingTo("120");
        assertThat(summary.investedValue()).isEqualByComparingTo("100");
        assertThat(summary.profitLoss()).isEqualByComparingTo("20");
        assertThat(summary.holdings().getFirst().exchange()).isEqualTo("NSE");
    }

    @Test
    void appliesVerifiedResearchEnrichmentWithoutChangingPositionCalculations() {
        HoldingResearchEnrichment enrichment = new HoldingResearchEnrichment(
            "NSE_EQ|ABC",
            "ADD / STRONG BUY",
            new BigDecimal("1.25000000"),
            new BigDecimal("2.50000000"),
            new BigDecimal("7.50000000"),
            "3–12M • 3Y+",
            15,
            "All Gates Passed",
            "—",
            true
        );
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput(
                "ABC",
                "Equity",
                new BigDecimal("2"),
                new BigDecimal("100"),
                new BigDecimal("125"),
                "NSE",
                enrichment
            )
        ));

        var holding = summary.holdings().getFirst();
        assertThat(holding.marketValue()).isEqualByComparingTo("250");
        assertThat(holding.profitLoss()).isEqualByComparingTo("50");
        assertThat(holding.exchange()).isEqualTo("NSE");
        assertThat(holding.enrichment().action()).isEqualTo("ADD / STRONG BUY");
        assertThat(holding.enrichment().oneMonthChangePercentage())
            .isEqualByComparingTo("2.50000000");
        assertThat(holding.enrichment().positiveChecks()).isEqualTo(15);
    }

    @Test
    void marksMissingResearchWithoutFabricatingRatings() {
        PortfolioSummary summary = service.calculate(List.of(
            new HoldingInput("ABC", "Equity",
                BigDecimal.ONE, new BigDecimal("100"), new BigDecimal("125"), "NSE")
        ));

        var enrichment = summary.holdings().getFirst().enrichment();
        assertThat(enrichment.action()).isEqualTo("NOT RATED");
        assertThat(enrichment.horizon()).isEqualTo("—");
        assertThat(enrichment.positiveChecks()).isNull();
    }
}
