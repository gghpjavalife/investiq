package com.investiq.equities.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    @Test
    void classifiesIndependentPythonInvestmentHorizonsFromNestedFinancialData() {
        JevEligibilityPolicy.InvestmentClassification result =
            JevEligibilityPolicy.classifyInvestment(
                Map.of("last_price", 120.0, "volume", 100_000.0),
                Map.of("sma_200", 100.0),
                Map.ofEntries(
                    Map.entry("sector", "Technology"),
                    Map.entry("industry", "Software"),
                    Map.entry("quarterly_yoy_sales_growth_pct", 15.0),
                    Map.entry("quarterly_yoy_net_profit_growth_pct", 22.0),
                    Map.entry("quarterly_yoy_operating_profit_growth_pct", 12.0),
                    Map.entry("peg_ratio", 1.2),
                    Map.entry("promoter_pledge_pct", 4.0),
                    Map.entry("sales_cagr_3y_pct", 11.0),
                    Map.entry("profit_cagr_3y_pct", 13.0),
                    Map.entry("roce_pct", 20.0),
                    Map.entry("debt_to_equity", 0.5),
                    Map.entry("ocf_to_pat_3y", 1.0),
                    Map.entry("trailing_pe", 15.0),
                    Map.entry("five_year_median_pe", 15.0)
                )
            );

        assertThat(result.passShort()).isTrue();
        assertThat(result.passLong()).isTrue();
        assertThat(result.investmentTag()).isEqualTo("SHORT + LONG");
        assertThat(result.failedShort()).isEmpty();
        assertThat(result.failedLong()).isEmpty();
        assertThat(result.partialDataWarning()).isTrue();
        assertThat(result.missingMetrics()).containsExactly("broad_market_regime");
        assertThat(result.shortChecksPassed()).isEqualTo(7);
        assertThat(result.longChecksPassed()).isEqualTo(7);
    }

    @Test
    void appliesPythonBroadMarketRegimeToShortHorizonOnly() {
        Map<String, Object> quote = Map.of("last_price", 120.0, "volume", 100_000.0);
        Map<String, Object> features = Map.of("sma_200", 100.0);
        Map<String, Object> fundamentals = Map.ofEntries(
            Map.entry("sector", "Technology"),
            Map.entry("industry", "Software"),
            Map.entry("quarterly_yoy_sales_growth_pct", 15.0),
            Map.entry("quarterly_yoy_net_profit_growth_pct", 22.0),
            Map.entry("quarterly_yoy_operating_profit_growth_pct", 12.0),
            Map.entry("peg_ratio", 1.2),
            Map.entry("promoter_pledge_pct", 4.0),
            Map.entry("sales_cagr_3y_pct", 11.0),
            Map.entry("profit_cagr_3y_pct", 13.0),
            Map.entry("roce_pct", 20.0),
            Map.entry("debt_to_equity", 0.5),
            Map.entry("ocf_to_pat_3y", 1.0),
            Map.entry("trailing_pe", 15.0),
            Map.entry("five_year_median_pe", 15.0)
        );

        JevEligibilityPolicy.InvestmentClassification bullish =
            JevEligibilityPolicy.classifyInvestment(
                quote, features, fundamentals, Map.of("close", 120.0, "dma_200", 100.0)
            );
        JevEligibilityPolicy.InvestmentClassification bearish =
            JevEligibilityPolicy.classifyInvestment(
                quote, features, fundamentals, Map.of("close", 80.0, "dma_200", 100.0)
            );

        assertThat(bullish.passShort()).isTrue();
        assertThat(bullish.missingMetrics()).doesNotContain("broad_market_regime");
        assertThat(bullish.niftyPrice()).isEqualTo(120.0);
        assertThat(bearish.passShort()).isFalse();
        assertThat(bearish.passLong()).isTrue();
        assertThat(bearish.investmentTag()).isEqualTo("LONG-TERM");
        assertThat(bearish.marketRegimeWarning()).isTrue();
        assertThat(bearish.failedShort()).contains("broad_market_regime");
    }

    @Test
    void classifiesYahooWrappedPercentagesAndUsesLenderSpecificGates() {
        JevEligibilityPolicy.InvestmentClassification result =
            JevEligibilityPolicy.classifyInvestment(
                Map.of("last_price", 100.0, "volume", 100_000.0),
                Map.of("sma_200", 90.0),
                Map.ofEntries(
                    Map.entry("sector", "Financial Services"),
                    Map.entry("industry", "Commercial Banks"),
                    Map.entry("quarterlyRevenueGrowth", Map.of("raw", 0.15)),
                    Map.entry("quarterlyEarningsGrowth", Map.of("raw", 0.25)),
                    Map.entry("capitalAdequacyRatio", Map.of("raw", 0.18)),
                    Map.entry("returnOnAssets", Map.of("raw", 0.02)),
                    Map.entry("netNpa", 1.0),
                    Map.entry("pegRatio", 1.1),
                    Map.entry("promoterPledgePct", 3.0),
                    Map.entry("salesCagr3yPct", 12.0),
                    Map.entry("profitCagr3yPct", 14.0),
                    Map.entry("priceToBook", 1.1),
                    Map.entry("fiveYearMedianPb", 1.0),
                    Map.entry("piotroskiFScore", Map.of("raw", 1)),
                    Map.entry("altmanZScore", 0.1)
                )
            );

        assertThat(result.lender()).isTrue();
        assertThat(result.passShort()).isTrue();
        assertThat(result.passLong()).isTrue();
    }

    @Test
    void appliesEditableThresholdsAndDisabledRulesToTheSameCachedInputs() {
        JevEligibilityPolicy.Input input =
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1);
        JevEligibilityPolicy.Evaluation stricterPrice = JevEligibilityPolicy.evaluate(
            input,
            false,
            settings(true, 101.0, true, 50)
        );
        JevEligibilityPolicy.Input missingOptionalValues = new JevEligibilityPolicy.Input(
            1.0,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            50,
            "SHORT + LONG",
            false,
            1.2,
            eligibleFeatures(),
            List.of(),
            List.of()
        );
        JevEligibilityPolicy.Evaluation disabledRules = JevEligibilityPolicy.evaluate(
            missingOptionalValues,
            false,
            settings(false, 20.0, false, 50)
        );

        assertThat(stricterPrice.passed()).isFalse();
        assertThat(stricterPrice.gateReason()).isEqualTo("Price < \u20B9101");
        assertThat(stricterPrice.technicalScore()).isZero();
        assertThat(stricterPrice.rejectReasons()).contains("Last price below Rs 101");
        assertThat(disabledRules.passed()).isTrue();
    }

    @Test
    void eachEditableThresholdToggleIndependentlyControlsItsGate() {
        JevEligibilityPolicy.Input input =
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1);
        double[] thresholds = {101.0, 0.05, 100_001.0, 26.0, 49.0, 8.0, 3.3, 3.0};
        String[] names = {
            "minimum price",
            "maximum spread",
            "minimum daily volume",
            "minimum ADX",
            "maximum choppiness",
            "minimum Piotroski score",
            "minimum Altman Z-score",
            "maximum promoter pledge"
        };

        for (int gateIndex = 0; gateIndex < thresholds.length; gateIndex++) {
            JevEligibilityPolicy.Evaluation enabled = JevEligibilityPolicy.evaluate(
                input,
                false,
                settingsForGate(gateIndex, true, thresholds[gateIndex])
            );
            JevEligibilityPolicy.Evaluation disabled = JevEligibilityPolicy.evaluate(
                input,
                false,
                settingsForGate(gateIndex, false, thresholds[gateIndex])
            );

            assertThat(enabled.passed()).as(names[gateIndex] + " enabled").isFalse();
            assertThat(disabled.passed()).as(names[gateIndex] + " disabled").isTrue();
            assertThat(enabled.technicalScore())
                .as(names[gateIndex] + " gate failure matches the Python zero-score result")
                .isZero();
            assertThat(disabled.technicalScore())
                .as(names[gateIndex] + " disabled permits the technical score")
                .isEqualTo(93);
            assertThat(disabled.positiveChecks())
                .as(names[gateIndex] + " leaves positive-check count unchanged")
                .isEqualTo(enabled.positiveChecks());
        }
    }

    @Test
    void appliesEditableHistoryMinimumAndRejectsValuesBelowPythonMinimum() {
        JevEligibilityPolicy.Settings defaults = JevEligibilityPolicy.Settings.defaults();
        JevEligibilityPolicy.Input fiftyBars =
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1);
        JevEligibilityPolicy.Input sixtyBars =
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1, 60);
        JevEligibilityPolicy.Evaluation defaultMinimum =
            JevEligibilityPolicy.evaluate(fiftyBars, false, defaults);
        JevEligibilityPolicy.Evaluation stricterHistory =
            JevEligibilityPolicy.evaluate(
                fiftyBars,
                false,
                settings(true, 20.0, true, 60)
            );
        JevEligibilityPolicy.Evaluation meetsStricterHistory =
            JevEligibilityPolicy.evaluate(
                sixtyBars,
                false,
                settings(true, 20.0, true, 60)
            );

        assertThat(defaults.minHistoryBars()).isEqualTo(50);
        assertThat(defaultMinimum.passed()).isTrue();
        assertThat(stricterHistory.passed()).isFalse();
        assertThat(stricterHistory.gateReason()).isEqualTo("History < 60 bars");
        assertThat(meetsStricterHistory.passed()).isTrue();
        assertThatThrownBy(() -> settings(true, 20.0, true, 49))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("At least 50 history bars are required.");
    }

    @Test
    void historyBelowTheScreenMinimumIsNotRatedInsteadOfRejected() {
        JevEligibilityPolicy.Evaluation evaluation = JevEligibilityPolicy.evaluate(
            eligibleInput("SHORT + LONG", eligibleFeatures(), 0.1, 49),
            false
        );

        assertThat(evaluation.passed()).isFalse();
        assertThat(evaluation.signal()).isEqualTo("NOT RATED");
        assertThat(evaluation.technicalScore()).isZero();
        assertThat(evaluation.gateReason()).isEqualTo("History < 50 bars");
    }

    @Test
    void shortHorizonClassificationRequiresTheActualTwoHundredDayTrend() {
        JevEligibilityPolicy.InvestmentClassification result =
            JevEligibilityPolicy.classifyInvestment(
                Map.of("last_price", 120.0, "volume", 100_000.0),
                Map.of(),
                Map.ofEntries(
                    Map.entry("sector", "Technology"),
                    Map.entry("industry", "Software"),
                    Map.entry("quarterly_yoy_sales_growth_pct", 15.0),
                    Map.entry("quarterly_yoy_net_profit_growth_pct", 22.0),
                    Map.entry("quarterly_yoy_operating_profit_growth_pct", 12.0),
                    Map.entry("peg_ratio", 1.2),
                    Map.entry("promoter_pledge_pct", 4.0),
                    Map.entry("sales_cagr_3y_pct", 11.0),
                    Map.entry("profit_cagr_3y_pct", 13.0),
                    Map.entry("roce_pct", 20.0),
                    Map.entry("debt_to_equity", 0.5),
                    Map.entry("ocf_to_pat_3y", 1.0),
                    Map.entry("trailing_pe", 15.0),
                    Map.entry("five_year_median_pe", 15.0)
                )
            );

        assertThat(result.passShort()).isFalse();
        assertThat(result.passLong()).isTrue();
        assertThat(result.investmentTag()).isEqualTo("LONG-TERM");
        assertThat(result.missingMetrics()).contains("structural_trend");
    }

    private JevEligibilityPolicy.Settings settingsForGate(
        int gateIndex,
        boolean enabled,
        double threshold
    ) {
        JevEligibilityPolicy.Settings defaults = JevEligibilityPolicy.Settings.defaults();
        boolean[] enabledRules = {true, true, true, true, true, true, true, true};
        double[] thresholds = {
            defaults.minLastPrice(),
            defaults.maxSpreadPct(),
            defaults.minDailyVolume(),
            defaults.minAdxTrend(),
            defaults.maxChoppinessIndex(),
            defaults.minPiotroskiScore(),
            defaults.minAltmanZScore(),
            defaults.maxPromoterPledgePct()
        };
        enabledRules[gateIndex] = enabled;
        thresholds[gateIndex] = threshold;
        return new JevEligibilityPolicy.Settings(
            enabledRules[0], thresholds[0],
            enabledRules[1], thresholds[1],
            enabledRules[2], thresholds[2],
            enabledRules[3], thresholds[3],
            enabledRules[4], thresholds[4],
            enabledRules[5], thresholds[5],
            enabledRules[6], thresholds[6],
            enabledRules[7], thresholds[7],
            defaults.minHistoryBars()
        );
    }

    private JevEligibilityPolicy.Settings settings(
        boolean enableMinLastPrice,
        double minLastPrice,
        boolean enableOtherRules,
        int minHistoryBars
    ) {
        return new JevEligibilityPolicy.Settings(
            enableMinLastPrice,
            minLastPrice,
            enableOtherRules,
            0.75,
            enableOtherRules,
            50_000.0,
            enableOtherRules,
            18.0,
            enableOtherRules,
            61.8,
            enableOtherRules,
            4.0,
            enableOtherRules,
            1.81,
            enableOtherRules,
            25.0,
            minHistoryBars
        );
    }

    private JevEligibilityPolicy.Input eligibleInput(
        String horizon,
        Map<String, Object> features,
        Double spread
    ) {
        return eligibleInput(horizon, features, spread, 50);
    }

    private JevEligibilityPolicy.Input eligibleInput(
        String horizon,
        Map<String, Object> features,
        Double spread,
        int historyBars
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
            historyBars,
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
