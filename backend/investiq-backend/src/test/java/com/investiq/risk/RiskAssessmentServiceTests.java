package com.investiq.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.risk.model.RiskAssessment;
import com.investiq.risk.model.RiskCandidate;
import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.shared.exception.QuantityOutOfRangeException;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RiskAssessmentServiceTests {
    private static final ZonedDateTime NOW =
        ZonedDateTime.of(2026, 10, 5, 10, 30, 0, 0,
            ZoneId.of("Asia/Kolkata"));
    private final RiskAssessmentService service = new RiskAssessmentService();

    private List<RiskCandidate> candidates() {
        return List.of(
            candidate("TCS", "1000", "1200", "85"),
            candidate("HDFCBANK", "2000", "2300", "92")
        );
    }

    private RiskCandidate candidate(
        String ticker,
        String entry,
        String target,
        String confidence
    ) {
        return new RiskCandidate(
            ticker,
            new BigDecimal(entry),
            new BigDecimal(target),
            new BigDecimal(confidence),
            null
        );
    }

    @Test
    void marketExitUsesRunningHighWaterAndStrictThreeAtrBoundary() {
        var equalToBoundary = service.assessMarketExit(
            new BigDecimal("100"),
            new BigDecimal("70"),
            new BigDecimal("10")
        );
        var belowBoundary = service.assessMarketExit(
            new BigDecimal("100"),
            new BigDecimal("69.99"),
            new BigDecimal("10")
        );
        var newHigh = service.assessMarketExit(
            new BigDecimal("100"),
            new BigDecimal("110"),
            new BigDecimal("10")
        );
        var firstObservation = service.assessMarketExit(
            null,
            new BigDecimal("100"),
            new BigDecimal("10")
        );

        assertThat(equalToBoundary.highWaterPrice()).isEqualByComparingTo("100");
        assertThat(equalToBoundary.riskBoundary()).isEqualByComparingTo("70");
        assertThat(equalToBoundary.alertTriggered()).isFalse();
        assertThat(belowBoundary.alertTriggered()).isTrue();
        assertThat(newHigh.highWaterPrice()).isEqualByComparingTo("110");
        assertThat(newHigh.alertTriggered()).isFalse();
        assertThat(firstObservation.highWaterPrice()).isEqualByComparingTo("100");
    }

    @Test
    void marketExitRejectsMissingOrNonPositiveRequiredMarketInputs() {
        assertThatThrownBy(() -> service.assessMarketExit(
            null, null, new BigDecimal("10")
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.assessMarketExit(
            null, new BigDecimal("100"), BigDecimal.ZERO
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.assessMarketExit(
            BigDecimal.ZERO, new BigDecimal("100"), new BigDecimal("10")
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void circuitBreakerAtMinusThreeSetsBlockedState() {
        RiskAssessment result = service.assess(
            NOW, new BigDecimal("-3.0"), null, 0,
            new BigDecimal("50000"), new BigDecimal("100"),
            Set.of(1, 2, 3, 4, 5, 6), List.of(), candidates(), Set.of()
        );

        assertThat(result.approved()).isFalse();
        assertThat(result.guardrailStatus()).isEqualTo("BLOCKED");
        assertThat(result.warnings()).contains("24-hour buy lock");
    }

    @Test
    void tradingWindowAndPositionLimitBoundaries() {
        RiskAssessment weekend = service.assess(
            NOW.withHour(16), BigDecimal.ZERO, null, 0,
            new BigDecimal("50000"), new BigDecimal("100"),
            Set.of(2), List.of(), candidates(), Set.of()
        );
        assertThat(weekend.guardrailStatus()).isEqualTo("BLOCKED");

        RiskAssessment cap = service.assess(
            NOW, BigDecimal.ZERO, null, 8,
            new BigDecimal("50000"), new BigDecimal("100"),
            Set.of(3), List.of(), candidates(), Set.of()
        );
        assertThat(cap.guardrailStatus()).isEqualTo("BLOCKED");
        assertThat(cap.warnings()).contains("Eight-position focus cap reached");
    }

    @Test
    void confidenceBoundaryAndAllocationCap() {
        List<RiskCandidate> candidates = List.of(
            candidate("TCS", "1000", "1200", "85"),
            candidate("HDFCBANK", "2000", "2300", "92"),
            candidate("INFY", "1000", "1200", "69.9")
        );
        RiskAssessment result = service.assess(
            NOW, BigDecimal.ZERO, null, 0,
            new BigDecimal("50000"), new BigDecimal("40"),
            Set.of(1, 2, 3, 4, 5, 6), List.of(), candidates, Set.of()
        );

        assertThat(result.approved()).isTrue();
        assertThat(result.approvedTrades())
            .extracting(trade -> trade.ticker())
            .containsExactlyInAnyOrder("TCS", "HDFCBANK");
        assertThat(result.approvedTrades().stream()
            .map(trade -> trade.entryPrice().multiply(
                BigDecimal.valueOf(trade.quantity())))
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .compareTo(new BigDecimal("20000")) <= 0).isTrue();
    }

    @Test
    void scarceCashPrioritizesUnheldSectorThenConfidence() {
        List<RiskCandidate> candidates = List.of(
            candidate("HDFCBANK", "2000", "2300", "98"),
            candidate("TCS", "1000", "1200", "75")
        );
        RiskAssessment result = service.assess(
            NOW, BigDecimal.ZERO, null, 0,
            new BigDecimal("10000"), new BigDecimal("100"),
            Set.of(1, 2, 3, 4, 5, 6),
            List.of("Financials"), candidates, Set.of()
        );

        assertThat(result.approvedTrades()).hasSize(1);
        assertThat(result.approvedTrades().getFirst().ticker()).isEqualTo("TCS");
    }

    @Test
    void missingAndInvalidValuesDoNotApprove() {
        RiskAssessment result = service.assess(
            NOW, null, null, null,
            null, null,
            Set.of(1, 2, 3, 4, 5, 6),
            List.of(),
            List.of(
                new RiskCandidate("BAD", null, null, null, null),
                candidate("TCS", "0", "1200", "85")
            ),
            Set.of()
        );

        assertThat(result.approved()).isFalse();
    }

    @Test
    void sectorLookupReusesTheRiskModuleTickerMapping() {
        assertThat(service.sectorForTicker(" reliance ")).isEqualTo("Energy");
        assertThat(service.sectorForTicker("unknown")).isEqualTo("Unclassified");
    }

    @Test
    void wholeShareSizingUsesExactBigDecimalFloorAtZeroAndFractionalBoundaries() {
        assertThat(service.calculateWholeShareQuantity(
            new BigDecimal("10.00000000"),
            new BigDecimal("5.00000000")
        )).isEqualTo(2);
        assertThat(service.calculateWholeShareQuantity(
            new BigDecimal("9.99999999"),
            new BigDecimal("5")
        )).isEqualTo(1);
        assertThat(service.calculateWholeShareQuantity(
            new BigDecimal("4.99999999"),
            new BigDecimal("5")
        )).isZero();
        assertThat(service.calculateWholeShareQuantity(
            BigDecimal.ZERO,
            BigDecimal.ONE
        )).isZero();
        assertThat(service.calculateWholeShareQuantity(
            BigDecimal.ONE,
            null
        )).isZero();
        assertThat(service.calculateWholeShareQuantity(
            new BigDecimal(Integer.MAX_VALUE),
            BigDecimal.ONE
        )).isEqualTo(Integer.MAX_VALUE);
        assertThatThrownBy(() -> service.calculateWholeShareQuantity(
            new BigDecimal("2147483648"),
            BigDecimal.ONE
        ))
            .isInstanceOf(QuantityOutOfRangeException.class)
            .hasMessageContaining("supported integer range");
    }
}
