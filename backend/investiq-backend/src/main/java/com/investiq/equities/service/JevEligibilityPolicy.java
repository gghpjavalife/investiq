package com.investiq.equities.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class JevEligibilityPolicy {
    private static final double MIN_PRICE = 20.0;
    private static final double MAX_SPREAD_PCT = 0.75;
    private static final double MIN_DAILY_VOLUME = 50_000.0;
    private static final double MIN_ADX = 18.0;
    private static final double MAX_CHOPPINESS = 61.8;
    private static final double MIN_PIOTROSKI = 4.0;
    private static final double MIN_ALTMAN_Z = 1.81;
    private static final double MAX_PROMOTER_PLEDGE = 25.0;
    private static final int MIN_HISTORY_BARS = 50;
    private static final int MIN_POSITIVE_CHECKS = 8;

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
        if (input == null || !atLeast(input.lastPrice(), MIN_PRICE)) {
            return false;
        }
        if (!spreadGateSkipped
            && (!isUsableSpread(input.spreadPct())
                || input.spreadPct() > MAX_SPREAD_PCT)) {
            return false;
        }
        if (!atLeast(input.volume(), MIN_DAILY_VOLUME)
            || !atLeast(input.adx(), MIN_ADX)
            || !atMost(input.choppiness(), MAX_CHOPPINESS)) {
            return false;
        }
        if (below(input.piotroskiF(), MIN_PIOTROSKI)
            || below(input.altmanZ(), MIN_ALTMAN_Z)
            || above(input.promoterPledgePct(), MAX_PROMOTER_PLEDGE)) {
            return false;
        }
        return !Boolean.TRUE.equals(input.locked());
    }

    public static Evaluation evaluate(Input input, boolean spreadGateSkipped) {
        Input source = input == null
            ? new Input(null, null, null, null, null, null, null, null,
                null, "REJECT", false, null, Map.of(), List.of(), List.of())
            : input;
        int positives = positiveIndicatorCount(source.features());
        int score = technicalScore(source.features());
        boolean passed = passesCoreGates(source, spreadGateSkipped)
            && !isReject(source.horizonTag())
            && source.historyBars() != null
            && source.historyBars() >= MIN_HISTORY_BARS
            && positives >= MIN_POSITIVE_CHECKS;
        String signal = mapSignal(
            positives,
            source.relativeVolume(),
            source.horizonTag(),
            passed
        );
        List<String> rejectReasons = rejectionReasons(source, spreadGateSkipped, passed, positives);
        return new Evaluation(
            passed,
            positives,
            score,
            signal,
            gateReason(source, spreadGateSkipped, passed, positives, signal),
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
                case "adx_14" -> value != null && value >= MIN_ADX;
                case "choppiness_14" -> value != null && value <= MAX_CHOPPINESS;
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
        boolean passed,
        int positives
    ) {
        if (passed) {
            return List.of();
        }
        List<String> reasons = new ArrayList<>();
        if (input.lastPrice() == null || input.lastPrice() < MIN_PRICE) {
            reasons.add("Last price below Rs 20");
        }
        if (!spreadGateSkipped) {
            if (!isUsableSpread(input.spreadPct())) {
                reasons.add("Bid-ask spread is unavailable");
            } else if (input.spreadPct() > MAX_SPREAD_PCT) {
                reasons.add(String.format(
                    Locale.ROOT,
                    "Bid-ask spread %.2f%% above %.2f%%",
                    input.spreadPct(),
                    MAX_SPREAD_PCT
                ));
            }
        }
        if (!atLeast(input.volume(), MIN_DAILY_VOLUME)) {
            reasons.add("Daily volume " + (input.volume() == null
                ? "unavailable"
                : String.format(Locale.US, "%,.0f", input.volume()))
                + " below 50,000");
        }
        if (!atLeast(input.adx(), MIN_ADX)) {
            reasons.add("ADX " + (input.adx() == null
                ? "unavailable"
                : formatGeneral(input.adx())) + " below 18");
        }
        if (!atMost(input.choppiness(), MAX_CHOPPINESS)) {
            reasons.add("Choppiness " + (input.choppiness() == null
                ? "unavailable"
                : formatGeneral(input.choppiness())) + " above 61.8");
        }
        if (below(input.piotroskiF(), MIN_PIOTROSKI)) {
            reasons.add("Piotroski score " + formatGeneral(input.piotroskiF()) + " below 4");
        }
        if (below(input.altmanZ(), MIN_ALTMAN_Z)) {
            reasons.add("Altman Z-score " + formatGeneral(input.altmanZ()) + " below 1.81");
        }
        if (above(input.promoterPledgePct(), MAX_PROMOTER_PLEDGE)) {
            reasons.add("Promoter pledge " + formatGeneral(input.promoterPledgePct())
                + "% above 25%");
        }
        if (input.historyBars() == null || input.historyBars() < MIN_HISTORY_BARS) {
            reasons.add("History " + (input.historyBars() == null
                ? "unavailable"
                : input.historyBars()) + " bars below 50 required");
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
        if (input.lastPrice() == null || input.lastPrice() < MIN_PRICE) {
            return "Price < \u20B920";
        }
        if (!spreadGateSkipped) {
            if (!isUsableSpread(input.spreadPct())) {
                return "Spread unavailable";
            }
            if (input.spreadPct() > MAX_SPREAD_PCT) {
                return String.format(Locale.ROOT, "Wide Spread (%.2f%%)", input.spreadPct());
            }
        }
        if (!atLeast(input.volume(), MIN_DAILY_VOLUME)) {
            return "Low Volume";
        }
        if (below(input.piotroskiF(), MIN_PIOTROSKI)) {
            return "Weak Fund. (F" + formatGeneral(input.piotroskiF()) + ")";
        }
        if (below(input.altmanZ(), MIN_ALTMAN_Z)) {
            return String.format(Locale.ROOT, "Weak Fund. (Z%.1f)", input.altmanZ());
        }
        if (above(input.promoterPledgePct(), MAX_PROMOTER_PLEDGE)) {
            return String.format(Locale.ROOT, "High Pledge (%.1f%%)", input.promoterPledgePct());
        }
        if (!atLeast(input.adx(), MIN_ADX)) {
            return "ADX < 18";
        }
        if (!atMost(input.choppiness(), MAX_CHOPPINESS)) {
            return "High Chop (" + (input.choppiness() == null
                ? "\u2014"
                : String.format(Locale.ROOT, "%.1f", input.choppiness())) + ")";
        }
        if (input.historyBars() == null || input.historyBars() < MIN_HISTORY_BARS) {
            return "History < 50 bars";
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

    private static String formatGeneral(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
