package com.investiq.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.shared.exception.QuantityOutOfRangeException;
import com.investiq.trading.model.TradeResearch;
import com.investiq.trading.service.TradingResearchService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class TradingResearchServiceTests {
    private final TradingResearchService service =
        new TradingResearchService(new RiskAssessmentService());

    @Test
    void calculatesRiskRewardAndWholeShareQuantity() {
        TradeResearch research = service.research(
            " reliance ",
            new BigDecimal("110"),
            new BigDecimal("100"),
            new BigDecimal("120"),
            new BigDecimal("90"),
            new BigDecimal("999"),
            new BigDecimal("80"),
            "2-6 weeks",
            new BigDecimal("250")
        );

        assertThat(research.ticker()).isEqualTo("RELIANCE");
        assertThat(research.riskRewardRatio()).isEqualByComparingTo("2");
        assertThat(research.quantity()).isEqualTo(2);
        assertThat(research.valid()).isTrue();
    }

    @Test
    void riskRewardUsesHalfUpEightDecimalPrecisionAtRepeatingBoundary() {
        TradeResearch research = service.research(
            "ABC",
            new BigDecimal("100"),
            new BigDecimal("100"),
            new BigDecimal("101"),
            new BigDecimal("97"),
            BigDecimal.ONE,
            new BigDecimal("80"),
            "swing",
            new BigDecimal("1000")
        );

        assertThat(research.riskRewardRatio()).isEqualByComparingTo("0.33333333");
    }

    @Test
    void invalidGeometryAndMissingInputsAreRejected() {
        TradeResearch invalid = service.research(
            "ABC",
            null,
            new BigDecimal("100"),
            new BigDecimal("95"),
            new BigDecimal("90"),
            new BigDecimal("1"),
            new BigDecimal("80"),
            "swing",
            new BigDecimal("1000")
        );

        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.quantity()).isZero();
    }

    @Test
    void rebalanceSizingMatchesPythonFixtures() {
        assertThat(service.rebalanceQuantity(
            "ADD", 10, new BigDecimal("100"), new BigDecimal("250")
        )).isEqualTo(2);
        assertThat(service.rebalanceQuantity(
            "ADD", 10, BigDecimal.ZERO, new BigDecimal("250")
        )).isZero();
        assertThat(service.rebalanceQuantity(
            "TRIM", 10, new BigDecimal("100"), new BigDecimal("250")
        )).isEqualTo(-2);
        assertThat(service.rebalanceQuantity(
            "TRIM", 2, new BigDecimal("100"), new BigDecimal("250")
        )).isEqualTo(-1);
        assertThat(service.rebalanceQuantity(
            "TRIM", 0, new BigDecimal("100"), new BigDecimal("250")
        )).isZero();
    }

    @Test
    void rebalanceSizingRejectsCountsOutsideTheIntegerResponseRange() {
        assertThatThrownBy(() -> service.rebalanceQuantity(
            "ADD",
            0,
            BigDecimal.ONE,
            new BigDecimal("2147483648")
        ))
            .isInstanceOf(QuantityOutOfRangeException.class)
            .hasMessageContaining("supported integer range");
    }

    @Test
    void quantityValidationRejectsFractionsAndOversell() {
        assertThat(service.validateQuantity(
            new BigDecimal("10"), new BigDecimal("-1.5")
        )).isFalse();
        assertThat(service.validateQuantity(
            new BigDecimal("10"), new BigDecimal("-11")
        )).isFalse();
        assertThat(service.validateQuantity(
            new BigDecimal("10"), new BigDecimal("-10")
        )).isTrue();
        assertThat(service.validateQuantity(
            BigDecimal.ZERO, new BigDecimal("-11")
        )).isTrue();
    }

    @Test
    void quantityValidationCoversZeroMissingAndSafeIntegerBoundaries() {
        assertThat(service.validateQuantity(BigDecimal.ZERO, null)).isFalse();
        assertThat(service.validateQuantity(BigDecimal.ZERO, BigDecimal.ZERO)).isTrue();
        assertThat(service.validateQuantity(
            BigDecimal.ZERO,
            new BigDecimal("9007199254740991")
        )).isTrue();
        assertThat(service.validateQuantity(
            BigDecimal.ZERO,
            new BigDecimal("9007199254740992")
        )).isFalse();
    }
}
