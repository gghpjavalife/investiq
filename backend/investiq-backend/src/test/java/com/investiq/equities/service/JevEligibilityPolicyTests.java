package com.investiq.equities.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JevEligibilityPolicyTests {
    @Test
    void recalculatesEligibilityAndTechnicalScoreFromCachedFeatures() {
        JevEligibilityPolicy.Evaluation evaluation = JevEligibilityPolicy.evaluate(
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1),
            false
        );

        assertThat(evaluation.passed()).isTrue();
        assertThat(evaluation.positiveChecks()).isEqualTo(17);
        assertThat(evaluation.technicalScore()).isEqualTo(93);
        assertThat(evaluation.signal()).isEqualTo("STRONG BUY");
        assertThat(evaluation.gateReason()).isEqualTo("All Gates Passed");
    }

    @Test
    void rejectsCachedRowsWithPythonHorizonOrPositiveCheckFailures() {
        JevEligibilityPolicy.Evaluation horizonRejected = JevEligibilityPolicy.evaluate(
            eligibleInput("REJECT", eligibleFeatures(), 0.1),
            false
        );
        JevEligibilityPolicy.Evaluation insufficientFeatures = JevEligibilityPolicy.evaluate(
            eligibleInput(
                "SHORT + LONG",
                Map.of("last_price", 100.0, "rsi_14", 56.0),
                0.1
            ),
            false
        );

        assertThat(horizonRejected.passed()).isFalse();
        assertThat(horizonRejected.signal()).isEqualTo("REJECTED");
        assertThat(horizonRejected.gateReason()).isEqualTo("Horizon REJECT");
        assertThat(horizonRejected.rejectReasons())
            .anyMatch(reason -> reason.startsWith("Horizon REJECT:"));
        assertThat(insufficientFeatures.passed()).isFalse();
        assertThat(insufficientFeatures.gateReason()).isEqualTo("Tech < 1/22");
    }

    @Test
    void skipsSpreadGateWhenAtLeastNinetyFivePercentOfSnapshotSpreadsAreUnusable() {
        JevEligibilityPolicy.Input input = eligibleInput(
            "SHORT + LONG",
            eligibleFeatures(),
            null
        );

        assertThat(JevEligibilityPolicy.shouldSkipSpreadGate(List.of(input))).isTrue();
        assertThat(JevEligibilityPolicy.evaluate(input, true).passed()).isTrue();
        assertThat(JevEligibilityPolicy.evaluate(input, false).passed()).isFalse();
    }

    @Test
    void rendersFundamentalGradeFromTheMappedSourceValues() {
        assertThat(JevEligibilityPolicy.fundamentalGradeLabel(7.0, 3.2))
            .isEqualTo("F7 \u2022 Z3.2");
        assertThat(JevEligibilityPolicy.fundamentalGradeLabel(null, 3.2))
            .isEqualTo("F\u2014 \u2022 Z3.2");
        assertThat(JevEligibilityPolicy.fundamentalGradeLabel(null, null))
            .isEqualTo("\u2014");
    }

    private JevEligibilityPolicy.Input eligibleInput(
        String horizon,
        Map<String, Object> features,
        Double spread
    ) {
        return new JevEligibilityPolicy.Input(
            100.0,
            spread,
            100_000.0,
            25.0,
            50.0,
            7.0,
            3.2,
            4.0,
            50,
            horizon,
            false,
            1.2,
            features,
            List.of(),
            List.of()
        );
    }

    private Map<String, Object> eligibleFeatures() {
        return Map.ofEntries(
            Map.entry("last_price", 100.0),
            Map.entry("sma_20", 90.0),
            Map.entry("sma_50", 90.0),
            Map.entry("sma_200", 80.0),
            Map.entry("ema_21", 95.0),
            Map.entry("macd_line", 2.0),
            Map.entry("macd_signal", 1.0),
            Map.entry("macd_hist", 0.5),
            Map.entry("rsi_14", 56.0),
            Map.entry("bb_lower", 85.0),
            Map.entry("adx_14", 25.0),
            Map.entry("choppiness_14", 50.0),
            Map.entry("mfi_14", 60.0),
            Map.entry("vpt", 1.0),
            Map.entry("rvol_20", 1.2),
            Map.entry("stoch_k", 50.0),
            Map.entry("roc_10", 1.0),
            Map.entry("dist_52w_high_pct", -5.0),
            Map.entry("above_vwap", false)
        );
    }
}
