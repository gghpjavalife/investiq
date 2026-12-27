package com.investiq.equities.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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
        List<String> failedLong,
        boolean lender
    ) {
        public Input {
            features = features == null ? Map.of() : features;
            failedShort = failedShort == null ? List.of() : List.copyOf(failedShort);
            failedLong = failedLong == null ? List.of() : List.copyOf(failedLong);
        }

        public Input(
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
            this(
                lastPrice, spreadPct, volume, adx, choppiness, piotroskiF, altmanZ,
                promoterPledgePct, historyBars, horizonTag, locked, relativeVolume,
                features, failedShort, failedLong, false
            );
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

    public record InvestmentClassification(
        boolean passShort,
        boolean passLong,
        String investmentTag,
        List<String> failedShort,
        List<String> failedLong,
        List<String> missingMetrics,
        boolean partialDataWarning,
        boolean marketRegimeWarning,
        boolean lender,
        int shortChecksPassed,
        int shortChecksAvailable,
        int longChecksPassed,
        int longChecksAvailable,
        Double piotroskiF,
        Double altmanZ,
        Double promoterPledgePct,
        Double niftyPrice,
        Double niftyDma200
    ) {
        public InvestmentClassification {
            failedShort = List.copyOf(failedShort);
            failedLong = List.copyOf(failedLong);
            missingMetrics = List.copyOf(missingMetrics);
        }
    }

    private record Check(String name, boolean passed) { }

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
        if (!input.lender() && configured.enableMinPiotroskiScore()
                && below(input.piotroskiF(), configured.minPiotroskiScore())
            || !input.lender() && configured.enableMinAltmanZScore()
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
        boolean coreGatesPassed = passesCoreGates(source, spreadGateSkipped, configured);
        boolean historyReady = source.historyBars() != null
            && source.historyBars() >= configured.minHistoryBars();
        int score = coreGatesPassed && historyReady ? technicalScore(source.features()) : 0;
        boolean passed = coreGatesPassed
            && !isReject(source.horizonTag())
            && historyReady
            && positives >= MIN_POSITIVE_CHECKS;
        String signal = historyReady
            ? mapSignal(positives, source.relativeVolume(), source.horizonTag(), passed)
            : "NOT RATED";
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

    public static InvestmentClassification classifyInvestment(
            Map<String, Object> quote,
            Map<String, Object> features,
            Map<String, Object> fundamentals
        ) {
        return classifyInvestment(quote, features, fundamentals, Map.of());
    }

    public static InvestmentClassification classifyInvestment(
            Map<String, Object> quote,
            Map<String, Object> features,
            Map<String, Object> fundamentals,
            Map<String, Object> marketRegime
        ) {
            Map<String, Object> liveQuote = quote == null ? Map.of() : quote;
            Map<String, Object> technical = features == null ? Map.of() : features;
            Map<String, Object> financials = fundamentals == null ? Map.of() : fundamentals;
            Map<String, Object> market = marketRegime == null ? Map.of() : marketRegime;
            boolean lender = isLender(financials);
            List<Check> shortChecks = new ArrayList<>();
            List<Check> longChecks = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            Double niftyPrice = first(
                number(market.get("nifty_price")),
                number(market.get("close"))
            );
            Double niftyDma200 = first(
                number(market.get("nifty_dma_200")),
                number(market.get("dma_200"))
            );
            Boolean marketRegimePass = niftyPrice == null || niftyDma200 == null
                ? null
                : niftyPrice > niftyDma200;
            investmentCheck(
                shortChecks,
                missing,
                "broad_market_regime",
                marketRegimePass
            );
            for (String field : List.of("sector", "industry")) {
                if (metricText(financials, field) == null) {
                    missing.add(field);
                }
            }

            Double price = first(number(liveQuote.get("last_price")), number(technical.get("last_price")));
            Double dma200 = first(number(technical.get("dma_200")), number(technical.get("sma_200")));
            Boolean structuralTrendPass = price == null || dma200 == null
                ? null
                : price > dma200;
            investmentCheck(shortChecks, missing, "structural_trend",
                structuralTrendPass);

            Double salesGrowth = metric(financials, true,
                "quarterly_yoy_sales_growth_pct", "quarterly_sales_growth_yoy_pct",
                "quarterly_revenue_growth_yoy_pct", "sales_growth_yoy_pct",
                "revenue_growth_yoy_pct", "quarterlyRevenueGrowth", "revenueGrowth");
            Double profitGrowth = metric(financials, true,
                "quarterly_yoy_net_profit_growth_pct", "quarterly_pat_growth_yoy_pct",
                "quarterly_profit_growth_yoy_pct", "net_profit_growth_yoy_pct",
                "quarterlyEarningsGrowth", "earningsGrowth");
            Double operatingProfitGrowth = metric(financials, true,
                "quarterly_yoy_operating_profit_growth_pct",
                "quarterly_operating_profit_growth_yoy_pct", "quarterly_ebit_growth_yoy_pct",
                "quarterly_ebitda_growth_yoy_pct", "operating_profit_growth_yoy_pct",
                "ebit_growth_yoy_pct");
            investmentCheck(shortChecks, missing, "quarterly_sales_growth",
                salesGrowth == null ? null : salesGrowth >= 12);
            investmentCheck(shortChecks, missing, "quarterly_pat_growth",
                profitGrowth == null ? null : profitGrowth >= 15);
            investmentCheck(shortChecks, missing, "quarterly_operating_profit_growth",
                operatingProfitGrowth == null ? null : operatingProfitGrowth >= 10);

            Double peg = metric(financials, false, "peg_ratio", "pegRatio");
            Boolean shortValuationPass;
            if (peg != null) {
                shortValuationPass = peg > 0 && peg <= 1.5;
            } else {
                missing.add("peg_ratio");
                Double forwardPe = metric(financials, false, "forward_pe", "forwardPE");
                if (forwardPe != null && profitGrowth != null && profitGrowth > 20) {
                    shortValuationPass = forwardPe <= 25;
                } else if (profitGrowth != null && profitGrowth <= 20) {
                    shortValuationPass = false;
                } else {
                    shortValuationPass = null;
                }
            }
            investmentCheck(shortChecks, missing, "growth_valuation",
                shortValuationPass);
            Double volume = number(liveQuote.get("volume"));
            Double turnover = price == null || volume == null ? null : price * volume;
            investmentCheck(shortChecks, missing, "daily_rupee_turnover",
                turnover == null ? null : turnover >= 10_000_000);
            Double pledge = metric(financials, false,
                "promoter_pledge_pct", "promoter_pledge", "promoterPledgePct");
            investmentCheck(shortChecks, missing, "short_term_promoter_pledge",
                pledge == null ? null : pledge <= 15);

            Double salesCagr = metric(financials, true,
                "sales_cagr_3y_pct", "three_year_sales_cagr_pct", "sales_3y_cagr_pct");
            Double profitCagr = metric(financials, true,
                "profit_cagr_3y_pct", "three_year_profit_cagr_pct", "pat_3y_cagr_pct");
            investmentCheck(longChecks, missing, "three_year_sales_cagr",
                salesCagr == null ? null : salesCagr >= 10);
            investmentCheck(longChecks, missing, "three_year_profit_cagr",
                profitCagr == null ? null : profitCagr >= 12);

            Double currentValuation;
            Double medianValuation;
            if (lender) {
                Double roa = metric(financials, true,
                    "roa_pct", "return_on_assets_pct", "returnOnAssets");
                Double netNpa = metric(financials, false, "net_npa_pct", "net_npa", "netNpa");
                Double car = metric(financials, true,
                    "capital_adequacy_ratio_pct", "car_pct", "capitalAdequacyRatio");
                investmentCheck(longChecks, missing, "lender_roa",
                    roa == null ? null : roa >= 1.2);
                investmentCheck(longChecks, missing, "lender_net_npa",
                    netNpa == null ? null : netNpa <= 1.2);
                investmentCheck(longChecks, missing, "capital_adequacy_ratio",
                    car == null ? null : car >= 15);
                currentValuation = metric(financials, false, "price_to_book", "priceToBook", "pb_ratio");
                medianValuation = metric(financials, false,
                    "five_year_median_pb", "pb_5y_median", "price_to_book_5y_median");
            } else {
                Double roce = metric(financials, true,
                    "roce_pct", "return_on_capital_employed_pct", "roce");
                Double roe = metric(financials, true,
                    "roe_pct", "return_on_equity_pct", "returnOnEquity");
                Boolean efficiency;
                if (roce != null) {
                    efficiency = roce >= 15;
                } else if (roe != null) {
                    missing.add("capital_efficiency_roce");
                    efficiency = roe >= 15;
                } else {
                    missing.add("capital_efficiency_roce_or_roe");
                    efficiency = null;
                }
                investmentCheck(longChecks, missing, "capital_efficiency", efficiency);
                Double debtToEquity = metric(financials, false, "debt_to_equity", "debtToEquity");
                investmentCheck(longChecks, missing, "debt_to_equity",
                    debtToEquity == null ? null : debtToEquity <= 0.6);
                Double ocfPat = metric(financials, false,
                    "ocf_to_pat_3y", "three_year_ocf_pat_ratio", "cumulative_ocf_pat_ratio");
                if (ocfPat == null) {
                    Double ocf = metric(financials, false,
                        "operating_cash_flow_3y", "cumulative_operating_cash_flow_3y");
                    Double pat = metric(financials, false, "cumulative_pat_3y", "pat_3y_cumulative");
                    if (ocf != null && pat != null && pat != 0) {
                        ocfPat = ocf / pat;
                    }
                }
                investmentCheck(longChecks, missing, "three_year_ocf_pat",
                    ocfPat == null ? null : ocfPat >= 0.8);
                currentValuation = metric(financials, false,
                    "trailing_pe", "trailingPE", "current_pe", "pe_ratio");
                medianValuation = metric(financials, false,
                    "five_year_median_pe", "pe_5y_median", "price_earnings_5y_median");
            }
            investmentCheck(longChecks, missing, "long_term_promoter_pledge",
                pledge == null ? null : pledge <= 5);
            Boolean valuationPass = null;
            if (currentValuation != null && medianValuation != null) {
                valuationPass = currentValuation <= 1.2 * medianValuation;
            }
            investmentCheck(longChecks, missing, "five_year_median_valuation", valuationPass);

            boolean passShort = Boolean.TRUE.equals(structuralTrendPass)
                && bucketPasses(shortChecks)
                && !Boolean.FALSE.equals(marketRegimePass);
            boolean passLong = bucketPasses(longChecks);
            String tag = passShort && passLong ? "SHORT + LONG"
                : passShort ? "SHORT-TERM" : passLong ? "LONG-TERM" : "REJECT";
            return new InvestmentClassification(
                passShort,
                passLong,
                tag,
                failedChecks(shortChecks),
                failedChecks(longChecks),
                missing.stream().distinct().toList(),
                !missing.isEmpty(),
                Boolean.FALSE.equals(marketRegimePass),
                lender,
                passedChecks(shortChecks),
                shortChecks.size(),
                passedChecks(longChecks),
                longChecks.size(),
                metric(financials, false, "piotroski_f_score", "piotroskiFScore"),
                metric(financials, false, "altman_z_score"),
                pledge,
                niftyPrice,
                niftyDma200
            );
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
        if (!input.lender() && settings.enableMinPiotroskiScore()
            && below(input.piotroskiF(), settings.minPiotroskiScore())) {
            reasons.add("Piotroski score " + formatGeneral(input.piotroskiF()) + " below "
                + formatGeneral(settings.minPiotroskiScore()));
        }
        if (!input.lender() && settings.enableMinAltmanZScore()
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
        if (input.historyBars() == null || input.historyBars() < settings.minHistoryBars()) {
            return "History < " + settings.minHistoryBars() + " bars";
        }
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
        if (!input.lender() && settings.enableMinPiotroskiScore()
            && below(input.piotroskiF(), settings.minPiotroskiScore())) {
            return "Weak Fund. (F" + formatGeneral(input.piotroskiF()) + ")";
        }
        if (!input.lender() && settings.enableMinAltmanZScore()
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

    private static void investmentCheck(
        List<Check> checks,
        List<String> missing,
        String name,
        Boolean passed
    ) {
        if (passed == null) {
            missing.add(name);
        } else {
            checks.add(new Check(name, passed));
        }
    }

    private static boolean bucketPasses(List<Check> checks) {
        return !checks.isEmpty()
            && checks.stream().filter(Check::passed).count() * 5 >= checks.size() * 4;
    }

    private static int passedChecks(List<Check> checks) {
        return (int) checks.stream().filter(Check::passed).count();
    }

    private static List<String> failedChecks(List<Check> checks) {
        return checks.stream().filter(check -> !check.passed()).map(Check::name).toList();
    }

    private static Double metric(
        Map<String, Object> values,
        boolean percent,
        String... aliases
    ) {
        java.util.Set<String> tokens = java.util.Arrays.stream(aliases)
            .map(JevEligibilityPolicy::keyToken)
            .collect(java.util.stream.Collectors.toSet());
        return findMetric(values, tokens, percent);
    }

    private static Double findMetric(Object value, java.util.Set<String> aliases, boolean percent) {
        if (!(value instanceof Map<?, ?> mapping)) {
            return null;
        }
        for (Map.Entry<?, ?> entry : mapping.entrySet()) {
            Object candidate = entry.getValue();
            if (aliases.contains(keyToken(String.valueOf(entry.getKey())))) {
                if (candidate instanceof Map<?, ?> wrapped) {
                    candidate = wrapped.get("raw") != null
                        ? wrapped.get("raw")
                        : wrapped.get("value");
                }
                Double parsed = number(candidate);
                if (parsed != null) {
                    String token = keyToken(String.valueOf(entry.getKey()));
                    if (percent && Set.of(
                        keyToken("returnOnAssets"),
                        keyToken("returnOnEquity"),
                        keyToken("quarterlyRevenueGrowth"),
                        keyToken("revenueGrowth"),
                        keyToken("quarterlyEarningsGrowth"),
                        keyToken("earningsGrowth"),
                        keyToken("capitalAdequacyRatio")
                    ).contains(token)) {
                        if (!token.equals(keyToken("capitalAdequacyRatio"))
                            || Math.abs(parsed) <= 1) {
                            parsed *= 100;
                        }
                    } else if (token.equals(keyToken("debtToEquity"))) {
                        parsed /= 100;
                    }
                    return parsed;
                }
            }
            Double nested = findMetric(candidate, aliases, percent);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static String metricText(Map<String, Object> values, String... aliases) {
        java.util.Set<String> tokens = java.util.Arrays.stream(aliases)
            .map(JevEligibilityPolicy::keyToken)
            .collect(java.util.stream.Collectors.toSet());
        return findMetricText(values, tokens);
    }

    private static String findMetricText(Object value, java.util.Set<String> aliases) {
        if (!(value instanceof Map<?, ?> mapping)) {
            return null;
        }
        for (Map.Entry<?, ?> entry : mapping.entrySet()) {
            Object candidate = entry.getValue();
            if (aliases.contains(keyToken(String.valueOf(entry.getKey())))
                && candidate instanceof String text && !text.isBlank()) {
                return text.trim();
            }
            String nested = findMetricText(candidate, aliases);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static boolean isLender(Map<String, Object> fundamentals) {
        String industry = metricText(fundamentals, "industry");
        if (industry == null) {
            return false;
        }
        String value = industry.toLowerCase(Locale.ROOT);
        return List.of(
            "bank", "nbfc", "consumer finance", "housing finance", "microfinance", "credit"
        ).stream().anyMatch(value::contains);
    }

    private static String keyToken(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Double first(Double first, Double second) {
        return first == null ? second : first;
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
