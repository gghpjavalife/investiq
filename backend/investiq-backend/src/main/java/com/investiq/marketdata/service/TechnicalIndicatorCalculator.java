package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

@Component
public class TechnicalIndicatorCalculator {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MINIMUM_HISTORY_BARS = 50;
    private static final Map<String, Integer> INDICATOR_MINIMUM_BARS =
        Collections.unmodifiableMap(new TreeMap<>(Map.ofEntries(
        Map.entry("last_price", 1),
        Map.entry("sma_20", 20),
        Map.entry("sma_50", 50),
        Map.entry("sma_200", 200),
        Map.entry("ema_21", 21),
        Map.entry("macd_line", 26),
        Map.entry("macd_signal", 34),
        Map.entry("macd_hist", 34),
        Map.entry("rsi_14", 15),
        Map.entry("bb_upper", 20),
        Map.entry("bb_lower", 20),
        Map.entry("bb_width_pct", 20),
        Map.entry("atr_14", 14),
        Map.entry("atr_percentile", 20),
        Map.entry("squeeze_alert", 20),
        Map.entry("adx_14", 27),
        Map.entry("choppiness_14", 14),
        Map.entry("mfi_14", 15),
        Map.entry("vpt", 2),
        Map.entry("rvol_20", 20),
        Map.entry("stoch_k", 14),
        Map.entry("roc_10", 11),
        Map.entry("dist_52w_high_pct", 252),
        Map.entry("vwap", 1),
        Map.entry("above_vwap", 1)
    )));

    private record Candle(double open, double high, double low, double close, double volume,
                          LocalDate date) { }

    public int historyBarCount(JsonNode history, JsonNode quote) {
        List<Candle> candles = normalizedCandles(history);
        appendOrReplaceLiveCandle(candles, quote);
        return candles.size();
    }

    public Map<String, Object> calculate(JsonNode history, JsonNode quote) {
        List<Candle> candles = normalizedCandles(history);
        appendOrReplaceLiveCandle(candles, quote);
        if (candles.isEmpty()) {
            return Map.of("history_readiness", historyReadiness(0));
        }

        int size = candles.size();
        double[] open = new double[size];
        double[] high = new double[size];
        double[] low = new double[size];
        double[] close = new double[size];
        double[] volume = new double[size];
        for (int index = 0; index < size; index++) {
            Candle candle = candles.get(index);
            open[index] = candle.open();
            high[index] = candle.high();
            low[index] = candle.low();
            close[index] = candle.close();
            volume[index] = candle.volume();
        }

        double[] sma20 = rollingMean(close, 20, 20);
        double[] sma50 = rollingMean(close, 50, 50);
        double[] sma200 = rollingMean(close, 200, 200);
        double[] ema21 = ewm(close, 2.0 / 22.0);
        double[] ema12 = ewm(close, 2.0 / 13.0);
        double[] ema26 = ewm(close, 2.0 / 27.0);
        double[] macd = subtract(ema12, ema26);
        double[] macdSignal = ewm(macd, 2.0 / 10.0);
        double[] macdHistogram = subtract(macd, macdSignal);

        double[] delta = differences(close);
        double[] gains = new double[size];
        double[] losses = new double[size];
        gains[0] = Double.NaN;
        losses[0] = Double.NaN;
        for (int index = 1; index < size; index++) {
            gains[index] = Math.max(0, delta[index]);
            losses[index] = Math.max(0, -delta[index]);
        }
        double[] averageGain = ewm(gains, 1.0 / 14.0);
        double[] averageLoss = ewm(losses, 1.0 / 14.0);
        double[] rsi = new double[size];
        for (int index = 0; index < size; index++) {
            if (averageLoss[index] == 0) {
                rsi[index] = averageGain[index] > 0 ? 100 : 50;
            } else {
                double relativeStrength = averageGain[index] / averageLoss[index];
                rsi[index] = clamp(100 - 100 / (1 + relativeStrength), 0, 100);
            }
        }

        double[] bbStd = rollingStd(close, 20, 20);
        double[] bbUpper = new double[size];
        double[] bbLower = new double[size];
        double[] bbWidth = new double[size];
        for (int index = 0; index < size; index++) {
            bbUpper[index] = add(sma20[index], multiply(bbStd[index], 2));
            bbLower[index] = subtract(sma20[index], multiply(bbStd[index], 2));
            bbWidth[index] = finite(sma20[index]) && sma20[index] != 0
                ? (bbUpper[index] - bbLower[index]) / sma20[index] * 100
                : Double.NaN;
        }

        double[] trueRange = trueRange(high, low, close);
        double[] atr = ewm(trueRange, 1.0 / 14.0);
        Double atrPercentile = atrPercentile(atr);
        double[] keltnerUpper = new double[size];
        double[] keltnerLower = new double[size];
        for (int index = 0; index < size; index++) {
            keltnerUpper[index] = add(sma20[index], multiply(atr[index], 1.5));
            keltnerLower[index] = subtract(sma20[index], multiply(atr[index], 1.5));
        }
        Boolean squeeze = null;
        int last = size - 1;
        if (finite(bbUpper[last]) && finite(bbLower[last])
            && finite(keltnerUpper[last]) && finite(keltnerLower[last])) {
            squeeze = bbUpper[last] < keltnerUpper[last]
                && bbLower[last] > keltnerLower[last];
        }

        double[] plusDm = new double[size];
        double[] minusDm = new double[size];
        for (int index = 1; index < size; index++) {
            double upMove = high[index] - high[index - 1];
            double downMove = low[index - 1] - low[index];
            plusDm[index] = upMove > downMove && upMove > 0 ? upMove : 0;
            minusDm[index] = downMove > upMove && downMove > 0 ? downMove : 0;
        }
        double[] plusDi = new double[size];
        double[] minusDi = new double[size];
        double[] dx = new double[size];
        double[] smoothedPlus = ewm(plusDm, 1.0 / 14.0);
        double[] smoothedMinus = ewm(minusDm, 1.0 / 14.0);
        for (int index = 0; index < size; index++) {
            if (finite(atr[index]) && atr[index] != 0) {
                plusDi[index] = 100 * smoothedPlus[index] / atr[index];
                minusDi[index] = 100 * smoothedMinus[index] / atr[index];
            } else {
                plusDi[index] = Double.NaN;
                minusDi[index] = Double.NaN;
            }
            double directionalSum = plusDi[index] + minusDi[index];
            dx[index] = finite(directionalSum) && directionalSum != 0
                ? 100 * Math.abs(plusDi[index] - minusDi[index]) / directionalSum
                : 0;
        }
        double[] adx = ewm(dx, 1.0 / 14.0);

        double[] atrSum14 = rollingSum(trueRange, 14, 14);
        double[] high14 = rollingMax(high, 14, 14);
        double[] low14 = rollingMin(low, 14, 14);
        double[] choppiness = new double[size];
        for (int index = 0; index < size; index++) {
            double range = high14[index] - low14[index];
            choppiness[index] = finite(atrSum14[index]) && finite(range)
                && range != 0 && atrSum14[index] / range > 0
                ? 100 * Math.log10(atrSum14[index] / range) / Math.log10(14)
                : Double.NaN;
        }

        double[] typicalPrice = new double[size];
        double[] positiveFlow = new double[size];
        double[] negativeFlow = new double[size];
        double[] vpt = new double[size];
        double vptTotal = 0;
        for (int index = 0; index < size; index++) {
            typicalPrice[index] = (high[index] + low[index] + close[index]) / 3;
            if (index > 0) {
                double flow = typicalPrice[index] * volume[index];
                if (typicalPrice[index] > typicalPrice[index - 1]) {
                    positiveFlow[index] = flow;
                } else if (typicalPrice[index] < typicalPrice[index - 1]) {
                    negativeFlow[index] = flow;
                }
                if (close[index - 1] != 0) {
                    vptTotal += (close[index] - close[index - 1])
                        / close[index - 1] * volume[index];
                }
            }
            vpt[index] = vptTotal;
        }
        double[] positiveFlowSum = rollingSum(positiveFlow, 14, 14);
        double[] negativeFlowSum = rollingSum(negativeFlow, 14, 14);
        double[] mfi = new double[size];
        for (int index = 0; index < size; index++) {
            if (!finite(positiveFlowSum[index]) || !finite(negativeFlowSum[index])) {
                mfi[index] = 50;
            } else if (negativeFlowSum[index] == 0) {
                mfi[index] = positiveFlowSum[index] > 0 ? 100 : 50;
            } else {
                double ratio = positiveFlowSum[index] / negativeFlowSum[index];
                mfi[index] = 100 - 100 / (1 + ratio);
            }
        }

        double[] averageVolume20 = rollingMean(volume, 20, 20);
        double relativeVolume = finite(averageVolume20[last]) && averageVolume20[last] != 0
            ? volume[last] / averageVolume20[last]
            : Double.NaN;
        double[] stochastic = new double[size];
        double[] roc10 = new double[size];
        double[] high252 = rollingMax(high, 252, 252);
        double[] distance52Week = new double[size];
        for (int index = 0; index < size; index++) {
            double range = high14[index] - low14[index];
            stochastic[index] = finite(range) && range != 0
                ? (close[index] - low14[index]) / range * 100
                : Double.NaN;
            int previousIndex = index - 10;
            roc10[index] = previousIndex >= 0 && close[previousIndex] != 0
                ? (close[index] - close[previousIndex]) / close[previousIndex] * 100
                : Double.NaN;
            distance52Week[index] = finite(high252[index]) && high252[index] != 0
                ? (close[index] - high252[index]) / high252[index] * 100
                : Double.NaN;
        }

        Double vwap = quote == null
            ? null
            : firstNumber(quote.path("vwap"), quote.path("average_price"));
        if (vwap == null) {
            vwap = close[last];
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("last_price", roundWhenReady(close[last], size, "last_price", 2));
        result.put("sma_20", roundWhenReady(sma20[last], size, "sma_20", 2));
        result.put("sma_50", roundWhenReady(sma50[last], size, "sma_50", 2));
        result.put("sma_200", roundWhenReady(sma200[last], size, "sma_200", 2));
        result.put("ema_21", roundWhenReady(ema21[last], size, "ema_21", 2));
        result.put("macd_line", roundWhenReady(macd[last], size, "macd_line", 4));
        result.put("macd_signal", roundWhenReady(macdSignal[last], size, "macd_signal", 4));
        result.put("macd_hist", roundWhenReady(macdHistogram[last], size, "macd_hist", 4));
        result.put("rsi_14", roundWhenReady(rsi[last], size, "rsi_14", 2));
        result.put("bb_upper", roundWhenReady(bbUpper[last], size, "bb_upper", 2));
        result.put("bb_lower", roundWhenReady(bbLower[last], size, "bb_lower", 2));
        result.put("bb_width_pct", roundWhenReady(bbWidth[last], size, "bb_width_pct", 2));
        result.put("atr_14", roundWhenReady(atr[last], size, "atr_14", 2));
        result.put("atr_percentile",
            roundWhenReady(atrPercentile, size, "atr_percentile", 1));
        result.put("squeeze_alert", ready(size, "squeeze_alert") ? squeeze : null);
        result.put("adx_14", roundWhenReady(adx[last], size, "adx_14", 2));
        result.put("choppiness_14",
            roundWhenReady(choppiness[last], size, "choppiness_14", 2));
        result.put("mfi_14", roundWhenReady(mfi[last], size, "mfi_14", 2));
        result.put("vpt", roundWhenReady(vpt[last], size, "vpt", 2));
        result.put("rvol_20", roundWhenReady(relativeVolume, size, "rvol_20", 2));
        result.put("stoch_k", roundWhenReady(stochastic[last], size, "stoch_k", 2));
        result.put("roc_10", roundWhenReady(roc10[last], size, "roc_10", 2));
        result.put("dist_52w_high_pct",
            roundWhenReady(distance52Week[last], size, "dist_52w_high_pct", 2));
        result.put("vwap", roundWhenReady(vwap, size, "vwap", 2));
        result.put("above_vwap", ready(size, "above_vwap") && close[last] >= vwap);
        result.put("history_readiness", historyReadiness(size));
        return Collections.unmodifiableMap(result);
    }

    private Map<String, Object> historyReadiness(int bars) {
        Map<String, Integer> unavailable = new LinkedHashMap<>();
        INDICATOR_MINIMUM_BARS.forEach((indicator, requiredBars) -> {
            if (bars < requiredBars) {
                unavailable.put(indicator, requiredBars);
            }
        });
        String status = bars < MINIMUM_HISTORY_BARS
            ? "INSUFFICIENT_HISTORY"
            : unavailable.isEmpty() ? "READY" : "PARTIAL";
        String message = bars < MINIMUM_HISTORY_BARS
            ? "Technical verdict not rated: " + bars + "/" + MINIMUM_HISTORY_BARS
                + " history bars available."
            : unavailable.isEmpty()
                ? "All indicator lookbacks are available."
                : "Some indicators are unavailable until their full lookback is present.";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("bars_available", bars);
        result.put("technical_screen_minimum_bars", MINIMUM_HISTORY_BARS);
        result.put("verdict_minimum_bars", MINIMUM_HISTORY_BARS);
        result.put("positive_checks_required", 8);
        result.put("indicator_minimum_bars", INDICATOR_MINIMUM_BARS);
        result.put("unavailable_indicators", unavailable);
        result.put("message", message);
        return Collections.unmodifiableMap(result);
    }

    private boolean ready(int bars, String indicator) {
        return bars >= INDICATOR_MINIMUM_BARS.get(indicator);
    }

    private Double roundWhenReady(
        double value,
        int bars,
        String indicator,
        int digits
    ) {
        return ready(bars, indicator) ? round(value, digits) : null;
    }

    private Double roundWhenReady(
        Double value,
        int bars,
        String indicator,
        int digits
    ) {
        return ready(bars, indicator) ? round(value, digits) : null;
    }

    private List<Candle> normalizedCandles(JsonNode history) {
        List<Candle> candles = new ArrayList<>();
        if (history == null || !history.isArray()) {
            return candles;
        }
        for (JsonNode row : history) {
            double open = number(row.path("open"));
            double high = number(row.path("high"));
            double low = number(row.path("low"));
            double close = number(row.path("close"));
            double volume = number(row.path("volume"));
            if (!finite(open) || !finite(high) || !finite(low) || !finite(close)
                || open <= 0 || high <= 0 || low <= 0 || close <= 0
                || high < Math.max(open, Math.max(low, close))
                || low > Math.min(open, Math.min(high, close))
                || (finite(volume) && volume < 0)) {
                continue;
            }
            candles.add(new Candle(open, high, low, close, finite(volume) ? volume : 0,
                parseDate(row.path("trade_date").asText(row.path("date").asText("")))));
        }
        return candles;
    }

    private void appendOrReplaceLiveCandle(List<Candle> candles, JsonNode quote) {
        if (quote == null) {
            return;
        }
        double close = number(quote.path("last_price"));
        if (!finite(close) || close <= 0) {
            return;
        }
        JsonNode ohlc = quote.path("ohlc");
        double open = positiveOr(
            firstNumber(quote.path("open"), ohlc.path("open")),
            close
        );
        double high = Math.max(
            positiveOr(firstNumber(quote.path("high"), ohlc.path("high")), close),
            Math.max(open, close)
        );
        double low = Math.min(
            positiveOr(firstNumber(quote.path("low"), ohlc.path("low")), close),
            Math.min(open, close)
        );
        double volume = number(quote.path("volume"));
        if (!finite(volume) || volume < 0) {
            volume = 0;
        }
        LocalDate quoteDate = parseDate(quote.path("timestamp").asText(
            quote.path("last_trade_time").asText("")
        ));
        if (!candles.isEmpty() && quoteDate != null
            && quoteDate.equals(candles.get(candles.size() - 1).date())) {
            candles.set(candles.size() - 1, new Candle(open, high, low, close, volume, quoteDate));
        } else {
            candles.add(new Candle(open, high, low, close, volume, quoteDate));
        }
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(IST).toLocalDate();
        } catch (DateTimeParseException exception) {
            try {
                return Instant.parse(value).atZone(IST).toLocalDate();
            } catch (DateTimeParseException ignored) {
                try {
                    return LocalDate.parse(value.substring(0, Math.min(10, value.length())));
                } catch (DateTimeParseException invalid) {
                    return null;
                }
            }
        }
    }

    private double[] rollingMean(double[] values, int window, int minimumPeriods) {
        double[] result = rollingSum(values, window, minimumPeriods);
        for (int index = 0; index < values.length; index++) {
            int start = Math.max(0, index - window + 1);
            int count = index - start + 1;
            if (count >= minimumPeriods && finite(result[index])) {
                result[index] /= count;
            } else {
                result[index] = Double.NaN;
            }
        }
        return result;
    }

    private double[] rollingSum(double[] values, int window, int minimumPeriods) {
        double[] result = new double[values.length];
        for (int index = 0; index < values.length; index++) {
            int start = Math.max(0, index - window + 1);
            int count = 0;
            double sum = 0;
            for (int item = start; item <= index; item++) {
                if (finite(values[item])) {
                    sum += values[item];
                    count++;
                }
            }
            result[index] = count >= minimumPeriods ? sum : Double.NaN;
        }
        return result;
    }

    private double[] rollingStd(double[] values, int window, int minimumPeriods) {
        double[] result = new double[values.length];
        for (int index = 0; index < values.length; index++) {
            int start = Math.max(0, index - window + 1);
            int count = index - start + 1;
            if (count < minimumPeriods || count < 2) {
                result[index] = Double.NaN;
                continue;
            }
            double mean = 0;
            for (int item = start; item <= index; item++) {
                mean += values[item];
            }
            mean /= count;
            double squared = 0;
            for (int item = start; item <= index; item++) {
                double difference = values[item] - mean;
                squared += difference * difference;
            }
            result[index] = Math.sqrt(squared / (count - 1));
        }
        return result;
    }

    private double[] rollingMax(double[] values, int window, int minimumPeriods) {
        double[] result = new double[values.length];
        for (int index = 0; index < values.length; index++) {
            int start = Math.max(0, index - window + 1);
            if (index - start + 1 < minimumPeriods) {
                result[index] = Double.NaN;
                continue;
            }
            double maximum = Double.NEGATIVE_INFINITY;
            for (int item = start; item <= index; item++) {
                maximum = Math.max(maximum, values[item]);
            }
            result[index] = maximum;
        }
        return result;
    }

    private double[] rollingMin(double[] values, int window, int minimumPeriods) {
        double[] result = new double[values.length];
        for (int index = 0; index < values.length; index++) {
            int start = Math.max(0, index - window + 1);
            if (index - start + 1 < minimumPeriods) {
                result[index] = Double.NaN;
                continue;
            }
            double minimum = Double.POSITIVE_INFINITY;
            for (int item = start; item <= index; item++) {
                minimum = Math.min(minimum, values[item]);
            }
            result[index] = minimum;
        }
        return result;
    }

    private double[] ewm(double[] values, double alpha) {
        double[] result = new double[values.length];
        if (values.length == 0) {
            return result;
        }
        double previous = Double.NaN;
        for (int index = 0; index < values.length; index++) {
            if (!finite(values[index])) {
                result[index] = Double.NaN;
                continue;
            }
            result[index] = finite(previous)
                ? alpha * values[index] + (1 - alpha) * previous
                : values[index];
            previous = result[index];
        }
        return result;
    }

    private double[] trueRange(double[] high, double[] low, double[] close) {
        double[] result = new double[high.length];
        for (int index = 0; index < high.length; index++) {
            double range = high[index] - low[index];
            if (index > 0) {
                range = Math.max(range, Math.max(
                    Math.abs(high[index] - close[index - 1]),
                    Math.abs(low[index] - close[index - 1])
                ));
            }
            result[index] = range;
        }
        return result;
    }

    private double[] differences(double[] values) {
        double[] result = new double[values.length];
        for (int index = 1; index < values.length; index++) {
            result[index] = values[index] - values[index - 1];
        }
        return result;
    }

    private double[] subtract(double[] left, double[] right) {
        double[] result = new double[left.length];
        for (int index = 0; index < left.length; index++) {
            result[index] = left[index] - right[index];
        }
        return result;
    }

    private double add(double left, double right) {
        return finite(left) && finite(right) ? left + right : Double.NaN;
    }

    private double subtract(double left, double right) {
        return finite(left) && finite(right) ? left - right : Double.NaN;
    }

    private double multiply(double value, double factor) {
        return finite(value) ? value * factor : Double.NaN;
    }

    private Double atrPercentile(double[] atr) {
        int start = Math.max(0, atr.length - 100);
        int available = 0;
        int lessThanOrEqual = 0;
        double latest = atr[atr.length - 1];
        for (int index = start; index < atr.length; index++) {
            if (finite(atr[index])) {
                available++;
                if (atr[index] <= latest) {
                    lessThanOrEqual++;
                }
            }
        }
        return available >= 20 ? lessThanOrEqual * 100.0 / available : null;
    }

    private double number(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return Double.NaN;
        }
        try {
            double parsed = value.isNumber() ? value.doubleValue() : Double.parseDouble(value.asText());
            return Double.isFinite(parsed) ? parsed : Double.NaN;
        } catch (NumberFormatException exception) {
            return Double.NaN;
        }
    }

    private Double firstNumber(JsonNode first, JsonNode second) {
        double value = number(first);
        if (finite(value)) {
            return value;
        }
        value = number(second);
        return finite(value) ? value : null;
    }

    private double positiveOr(Double value, double fallback) {
        return value != null && Double.isFinite(value) && value > 0 ? value : fallback;
    }

    private Double round(Double value, int digits) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return new BigDecimal(value)
            .setScale(digits, RoundingMode.HALF_EVEN)
            .doubleValue();
    }

    private double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private boolean finite(double value) {
        return Double.isFinite(value);
    }
}
