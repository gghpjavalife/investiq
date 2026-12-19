package com.investiq.equities.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class JevEligibilityPolicy {
    private static final double POSITIVE_CHECK_ADX = 18.0;
    private static final double POSITIVE_CHECK_MAX_CHOPPINESS = 61.8;
    private static final int MIN_POSITIVE_CHECKS = 8;

    public record Settings(
        boolean enableMinLastPrice,
        double minLastPrice,
        boolean enableMaxSpreadPct,
        double maxSpreadPct,
        boolean enableMinDailyVolume,
        double minDailyVolume,
        boolean enableMinAdxTrend,
        double minAdxTrend,
        boolean enableMaxChoppinessIndex,
        double maxChoppinessIndex,
        boolean enableMinPiotroskiScore,
        double minPiotroskiScore,
        boolean enableMinAltmanZScore,
        double minAltmanZScore,
        boolean enableMaxPromoterPledgePct,
        double maxPromoterPledgePct,
        int minHistoryBars
    ) {
        public Settings {
            requireNonNegative("minLastPrice", minLastPrice);
            requireNonNegative("maxSpreadPct", maxSpreadPct);
            requireNonNegative("minDailyVolume", minDailyVolume);
            requireInteger("minDailyVolume", minDailyVolume);
            requireNonNegative("minAdxTrend", minAdxTrend);
            requireNonNegative("maxChoppinessIndex", maxChoppinessIndex);
            requireNonNegative("minPiotroskiScore", minPiotroskiScore);
            requireInteger("minPiotroskiScore", minPiotroskiScore);
            requireNonNegative("minAltmanZScore", minAltmanZScore);
            requireNonNegative("maxPromoterPledgePct", maxPromoterPledgePct);
            if (minHistoryBars < 50) {
                throw new IllegalArgumentException("At least 50 history bars are required.");
            }
        }

        public static Settings defaults() {
            return new Settings(
                true, 20.0,
                true, 0.75,
                true, 50_000.0,
                true, 18.0,
                true, 61.8,
                true, 4.0,
                true, 1.81,
                true, 25.0,
                50
            );
        }
    }

    public record Input(
        Double lastPrice,
        Double spreadPct,
        Double volume,
        Double adx,
        Double choppiness,
        Double piotroskiF,
        Double altmanZ,
        Double promoterPledgePct,
        Integer historyBars,
        String horizonTag,
        Boolean locked,
        Double relativeVolume,
        Map<String, Object> features,
        List<String> failedShort,
        List<String> failedLong
    ) {
        public Input {
            features = features == null ? Map.of() : features;
            failedShort = failedShort == null ? List.of() : List.copyOf(failedShort);
            failedLong = failedLong == null ? List.of() : List.copyOf(failedLong);
        }
    }

    public record Evaluation(
        boolean passed,
        int positiveChecks,
        int technicalScore,
        String signal,
        String gateReason,
        List<String> rejectReasons
    ) {
        public Evaluation {
            rejectReasons = List.copyOf(rejectReasons);
        }
    }

    private JevEligibilityPolicy() {
    }

    public static boolean shouldSkipSpreadGate(Collection<Input> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return false;
        }
        long unusable = inputs.stream()
            .filter(input -> input == null || !isUsableSpread(input.spreadPct()))
            .count();
        return (double) unusable / inputs.size() >= 0.95;
    }

    public static boolean passesCoreGates(Input input, boolean spreadGateSkipped) {
        return passesCoreGates(input, spreadGateSkipped, Settings.defaults());
    }

    public static boolean passesCoreGates(
        Input input,
        boolean spreadGateSkipped,
        Settings settings
    ) {
        Settings configured = settings == null ? Settings.defaults() : settings;
        if (input == null
            || !atLeast(input.lastPrice(), 0.0)
            || input.lastPrice() <= 0) {
            return false;
        }
        if (configured.enableMinLastPrice() && input.lastPrice() < configured.minLastPrice()) {
            return false;
        }
        if (configured.enableMaxSpreadPct()
            && !spreadGateSkipped
            && (!isUsableSpread(input.spreadPct())
                || input.spreadPct() > configured.maxSpreadPct())) {
            return false;
        }
        if (configured.enableMinDailyVolume()
            && !atLeast(input.volume(), configured.minDailyVolume())) {
            return false;
        }
        if (configured.enableMinAdxTrend()
            && !atLeast(input.adx(), configured.minAdxTrend())) {
            return false;
        }
        if (configured.enableMaxChoppinessIndex()
            && !atMost(input.choppiness(), configured.maxChoppinessIndex())) {
            return false;
        }
        if (configured.enableMinPiotroskiScore()
                && below(input.piotroskiF(), configured.minPiotroskiScore())
            || configured.enableMinAltmanZScore()
                && below(input.altmanZ(), configured.minAltmanZScore())
            || configured.enableMaxPromoterPledgePct()
                && above(input.promoterPledgePct(), configured.maxPromoterPledgePct())) {
            return false;
        }
        return !Boolean.TRUE.equals(input.locked());
    }

    public static Evaluation evaluate(Input input, boolean spreadGateSkipped) {
        return evaluate(input, spreadGateSkipped, Settings.defaults());
    }

    public static Evaluation evaluate(
        Input input,
        boolean spreadGateSkipped,
        Settings settings
    ) {
        Settings configured = settings == null ? Settings.defaults() : settings;
        Input source = input == null
            ? new Input(null, null, null, null, null, null, null, null,
                null, "REJECT", false, null, Map.of(), List.of(), List.of())
            : input;
        int positives = positiveIndicatorCount(source.features());
        int score = technicalScore(source.features());
        boolean passed = passesCoreGates(source, spreadGateSkipped, configured)
            && !isReject(source.horizonTag())
            && source.historyBars() != null
            && source.historyBars() >= configured.minHistoryBars()
            && positives >= MIN_POSITIVE_CHECKS;
        String signal = mapSignal(
            positives,
            source.relativeVolume(),
            source.horizonTag(),
            passed
        );
        List<String> rejectReasons = rejectionReasons(
            source,
            spreadGateSkipped,
            configured,
            passed,
            positives
        );
        return new Evaluation(
            passed,
            positives,
            score,
            signal,
            gateReason(source, spreadGateSkipped, configured, passed, positives, signal),
            rejectReasons
        );
    }

    public static int positiveIndicatorCount(Map<String, Object> features) {
        if (features == null) {
            return 0;
        }
        Double price = number(features.get("last_price"));
        Double macdLine = number(features.get("macd_line"));
        Double macdSignal = number(features.get("macd_signal"));
        int positives = 0;
        for (String name : List.of(
            "sma_20", "sma_50", "sma_200", "ema_21", "macd_line",
            "macd_signal", "macd_hist", "rsi_14", "bb_upper", "bb_lower",
            "bb_width_pct", "atr_14", "atr_percentile", "squeeze_alert",
            "adx_14", "choppiness_14", "mfi_14", "vpt", "rvol_20",
            "stoch_k", "roc_10", "dist_52w_high_pct"
        )) {
            Double value = number(features.get(name));
            boolean passed = switch (name) {
                case "sma_20", "sma_50", "sma_200", "ema_21", "bb_lower" ->
                    price != null && value != null && price > value;
                case "macd_line" ->
                    macdLine != null && macdSignal != null && macdLine > macdSignal;
                case "macd_signal", "macd_hist", "vpt", "roc_10" ->
                    value != null && value > 0;
                case "rsi_14" -> value != null && value >= 50 && value <= 70;
                case "adx_14" -> value != null && value >= POSITIVE_CHECK_ADX;
                case "choppiness_14" ->
                    value != null && value <= POSITIVE_CHECK_MAX_CHOPPINESS;
                case "mfi_14" -> value != null && value >= 50;
                case "rvol_20" -> value != null && value >= 1;
                case "stoch_k" -> value != null && value >= 20 && value <= 80;
                case "dist_52w_high_pct" -> value != null && value >= -10;
                default -> false;
            };
            if (passed) {
                positives++;
            }
        }
        return positives;
    }

    public static int technicalScore(Map<String, Object> features) {
        if (features == null || features.isEmpty()) {
            return 0;
        }
        int score = 50;
        Double lastPrice = number(features.get("last_price"));
        Double sma50 = number(features.get("sma_50"));
        Double sma200 = number(features.get("sma_200"));
        Double macdHistogram = number(features.get("macd_hist"));
        Double rsi = number(features.get("rsi_14"));
        Double relativeVolume = number(features.get("rvol_20"));
        if (lastPrice != null && sma50 != null && lastPrice > sma50) {
            score += 10;
        }
        if (sma50 != null && sma200 != null && sma50 > sma200) {
            score += 10;
        }
        if (macdHistogram != null && macdHistogram > 0) {
            score += 8;
        }
        if (rsi != null && rsi >= 50 && rsi <= 70) {
            score += 8;
        }
        if (Boolean.TRUE.equals(features.get("above_vwap"))) {
            score += 7;
        }
        if (relativeVolume != null && relativeVolume >= 1.2) {
            score += 7;
        }
        return Math.min(100, score);
    }

    public static String fundamentalGradeLabel(Double piotroskiF, Double altmanZ) {
        if (piotroskiF == null && altmanZ == null) {
            return "\u2014";
        }
        String fScore = piotroskiF == null ? "\u2014" : formatGeneral(piotroskiF);
        String zScore = altmanZ == null
            ? "\u2014"
            : String.format(Locale.ROOT, "%.1f", altmanZ);
        return "F" + fScore + " \u2022 Z" + zScore;
    }

    private static List<String> rejectionReasons(
        Input input,
        boolean spreadGateSkipped,
        Settings settings,
        boolean passed,
        int positives
    ) {
        if (passed) {
            return List.of();
        }
        List<String> reasons = new ArrayList<>();
        if (input.lastPrice() == null || !Double.isFinite(input.lastPrice())
            || input.lastPrice() <= 0) {
            reasons.add("Last price is unavailable or not positive");
        } else if (settings.enableMinLastPrice() && input.lastPrice() < settings.minLastPrice()) {
            reasons.add("Last price below Rs " + formatGeneral(settings.minLastPrice()));
        }
        if (settings.enableMaxSpreadPct() && !spreadGateSkipped) {
            if (!isUsableSpread(input.spreadPct())) {
                reasons.add("Bid-ask spread is unavailable");
            } else if (input.spreadPct() > settings.maxSpreadPct()) {
                reasons.add(String.format(
                    Locale.ROOT,
                    "Bid-ask spread %.2f%% above %.2f%%",
                    input.spreadPct(),
                    settings.maxSpreadPct()
                ));
            }
        }
        if (settings.enableMinDailyVolume()
            && !atLeast(input.volume(), settings.minDailyVolume())) {
            reasons.add("Daily volume " + (input.volume() == null
                ? "unavailable"
                : String.format(Locale.US, "%,.0f", input.volume()))
                + " below " + String.format(Locale.US, "%,.0f", settings.minDailyVolume()));
        }
        if (settings.enableMinAdxTrend() && !atLeast(input.adx(), settings.minAdxTrend())) {
            reasons.add("ADX " + (input.adx() == null
                ? "unavailable"
                : formatGeneral(input.adx())) + " below "
                + formatGeneral(settings.minAdxTrend()));
        }
        if (settings.enableMaxChoppinessIndex()
            && !atMost(input.choppiness(), settings.maxChoppinessIndex())) {
            reasons.add("Choppiness " + (input.choppiness() == null
                ? "unavailable"
                : formatGeneral(input.choppiness())) + " above "
                + formatGeneral(settings.maxChoppinessIndex()));
        }
        if (settings.enableMinPiotroskiScore()
            && below(input.piotroskiF(), settings.minPiotroskiScore())) {
            reasons.add("Piotroski score " + formatGeneral(input.piotroskiF()) + " below "
                + formatGeneral(settings.minPiotroskiScore()));
        }
        if (settings.enableMinAltmanZScore()
            && below(input.altmanZ(), settings.minAltmanZScore())) {
            reasons.add("Altman Z-score " + formatGeneral(input.altmanZ()) + " below "
                + formatGeneral(settings.minAltmanZScore()));
        }
        if (settings.enableMaxPromoterPledgePct()
            && above(input.promoterPledgePct(), settings.maxPromoterPledgePct())) {
            reasons.add("Promoter pledge " + formatGeneral(input.promoterPledgePct())
                + "% above " + formatGeneral(settings.maxPromoterPledgePct()) + "%");
        }
        if (input.historyBars() == null || input.historyBars() < settings.minHistoryBars()) {
            reasons.add("History " + (input.historyBars() == null
                ? "unavailable"
                : input.historyBars()) + " bars below " + settings.minHistoryBars()
                + " required");
        }
        if (Boolean.TRUE.equals(input.locked())) {
            reasons.add("Circuit-locked listing");
        }
        if (positives < MIN_POSITIVE_CHECKS) {
            reasons.add("Positive checks " + positives + "/22 below the minimum of 8");
        }
        if (isReject(input.horizonTag())) {
            reasons.removeIf(reason -> reason.startsWith("Horizon REJECT:"));
            List<String> failedChecks = new ArrayList<>(input.failedShort());
            for (String failed : input.failedLong()) {
                if (!failedChecks.contains(failed)) {
                    failedChecks.add(failed);
                }
            }
            reasons.add(failedChecks.isEmpty()
                ? "Horizon REJECT: fundamental checks did not meet either investment horizon"
                : "Horizon REJECT: failed fundamental checks: "
                    + String.join(", ", failedChecks));
        }
        if (reasons.isEmpty()) {
            reasons.add("Jev Gatekeeper rules rejected this listing");
        }
        return List.copyOf(reasons);
    }

    private static String gateReason(
        Input input,
        boolean spreadGateSkipped,
        Settings settings,
        boolean passed,
        int positives,
        String signal
    ) {
        if (isReject(input.horizonTag())) {
            return "Horizon REJECT";
        }
        if (positives < MIN_POSITIVE_CHECKS) {
            return "Tech < " + positives + "/22";
        }
        if (input.lastPrice() == null || !Double.isFinite(input.lastPrice())
            || input.lastPrice() <= 0) {
            return "Price unavailable";
        }
        if (settings.enableMinLastPrice() && input.lastPrice() < settings.minLastPrice()) {
            return "Price < \u20B9" + formatGeneral(settings.minLastPrice());
        }
        if (settings.enableMaxSpreadPct() && !spreadGateSkipped) {
            if (!isUsableSpread(input.spreadPct())) {
                return "Spread unavailable";
            }
            if (input.spreadPct() > settings.maxSpreadPct()) {
                return String.format(
                    Locale.ROOT,
                    "Wide Spread (%.2f%% > %.2f%%)",
                    input.spreadPct(),
                    settings.maxSpreadPct()
                );
            }
        }
        if (settings.enableMinDailyVolume()
            && !atLeast(input.volume(), settings.minDailyVolume())) {
            return "Low Volume";
        }
        if (settings.enableMinPiotroskiScore()
            && below(input.piotroskiF(), settings.minPiotroskiScore())) {
            return "Weak Fund. (F" + formatGeneral(input.piotroskiF()) + ")";
        }
        if (settings.enableMinAltmanZScore()
            && below(input.altmanZ(), settings.minAltmanZScore())) {
            return String.format(Locale.ROOT, "Weak Fund. (Z%.1f)", input.altmanZ());
        }
        if (settings.enableMaxPromoterPledgePct()
            && above(input.promoterPledgePct(), settings.maxPromoterPledgePct())) {
            return String.format(
                Locale.ROOT,
                "High Pledge (%.1f%% > %.1f%%)",
                input.promoterPledgePct(),
                settings.maxPromoterPledgePct()
            );
        }
        if (settings.enableMinAdxTrend()
            && !atLeast(input.adx(), settings.minAdxTrend())) {
            return "ADX < " + formatGeneral(settings.minAdxTrend());
        }
        if (settings.enableMaxChoppinessIndex()
            && !atMost(input.choppiness(), settings.maxChoppinessIndex())) {
            return "High Chop (" + (input.choppiness() == null
                ? "\u2014"
                : String.format(Locale.ROOT, "%.1f", input.choppiness())) + ")";
        }
        if (input.historyBars() == null || input.historyBars() < settings.minHistoryBars()) {
            return "History < " + settings.minHistoryBars() + " bars";
        }
        if (Boolean.TRUE.equals(input.locked())) {
            return "Circuit Locked";
        }
        if ("BUY".equals(signal)
            && positives >= 14
            && "SHORT + LONG".equalsIgnoreCase(trim(input.horizonTag()))
            && (input.relativeVolume() == null || input.relativeVolume() < 1.2)) {
            return input.relativeVolume() == null
                ? "Low Rel Vol (\u2014)"
                : String.format(Locale.ROOT, "Low Rel Vol (%.2fx)", input.relativeVolume());
        }
        return passed ? "All Gates Passed" : "Gate Failed";
    }

    private static String mapSignal(
        int positives,
        Double relativeVolume,
        String horizonTag,
        boolean passed
    ) {
        if (!passed || isReject(horizonTag) || positives < MIN_POSITIVE_CHECKS) {
            return "REJECTED";
        }
        if (positives >= 15
            || (positives >= 14
                && relativeVolume != null
                && relativeVolume >= 1.2
                && "SHORT + LONG".equalsIgnoreCase(trim(horizonTag)))) {
            return "STRONG BUY";
        }
        return positives >= 12 ? "BUY" : "WATCH";
    }

    private static boolean isUsableSpread(Double value) {
        return value != null && Double.isFinite(value) && value >= 0;
    }

    private static boolean atLeast(Double value, double threshold) {
        return value != null && Double.isFinite(value) && value >= threshold;
    }

    private static boolean atMost(Double value, double threshold) {
        return value != null && Double.isFinite(value) && value <= threshold;
    }

    private static boolean below(Double value, double threshold) {
        return value != null && Double.isFinite(value) && value < threshold;
    }

    private static boolean above(Double value, double threshold) {
        return value != null && Double.isFinite(value) && value > threshold;
    }

    private static boolean isReject(String value) {
        return value != null && "REJECT".equalsIgnoreCase(value.trim());
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static Double number(Object value) {
        if (value == null) {
            return null;
        }
        try {
            double parsed = value instanceof Number number
                ? number.doubleValue()
                : Double.parseDouble(String.valueOf(value));
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static void requireNonNegative(String name, double value) {
        if (!Double.isFinite(value) || value < 0) {
            throw new IllegalArgumentException(name + " must be a finite non-negative number.");
        }
    }

    private static void requireInteger(String name, double value) {
        if (value != Math.rint(value)) {
            throw new IllegalArgumentException(name + " must be a whole number.");
        }
    }

    private static String formatGeneral(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
