package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TechnicalIndicatorCalculatorTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final TechnicalIndicatorCalculator calculator =
        new TechnicalIndicatorCalculator();

    @Test
    void calculatesPythonStageTwoIndicatorShapeForFlatHistory() {
        MapView features = calculate(260, null);

        assertThat(features.map()).containsKeys(
            "sma_20", "sma_50", "sma_200", "ema_21",
            "macd_line", "macd_signal", "macd_hist", "rsi_14",
            "bb_upper", "bb_lower", "bb_width_pct", "atr_14",
            "atr_percentile", "squeeze_alert", "adx_14",
            "choppiness_14", "mfi_14", "vpt", "rvol_20",
            "stoch_k", "roc_10", "dist_52w_high_pct", "vwap", "above_vwap"
        );
        assertThat(features.map().keySet()).containsAll(Set.of(
            "last_price", "rsi_14", "adx_14", "rvol_20", "above_vwap"
        ));
        assertThat(features.number("last_price")).isEqualTo(100.0);
        assertThat(features.number("sma_200")).isEqualTo(100.0);
        assertThat(features.number("rsi_14")).isEqualTo(50.0);
        assertThat(features.number("adx_14")).isEqualTo(0.0);
        assertThat(features.number("mfi_14")).isEqualTo(50.0);
        assertThat(features.number("rvol_20")).isEqualTo(1.0);
        assertThat(features.number("dist_52w_high_pct")).isEqualTo(0.0);
        assertThat(features.map().get("choppiness_14")).isNull();
    }

    @Test
    void matchesPythonStageTwoNumericalFixtureForRisingPrices() {
        JsonNode history = risingCandles(60);

        MapView features = new MapView(calculator.calculate(history, null));

        assertThat(features.number("last_price")).isEqualTo(159.0);
        assertThat(features.number("sma_20")).isEqualTo(149.5);
        assertThat(features.number("sma_50")).isEqualTo(134.5);
        assertThat(features.number("sma_200")).isEqualTo(129.5);
        assertThat(features.number("ema_21")).isEqualTo(149.04);
        assertThat(features.number("macd_line")).isEqualTo(6.867);
        assertThat(features.number("macd_signal")).isEqualTo(6.805);
        assertThat(features.number("macd_hist")).isEqualTo(0.062);
        assertThat(features.number("rsi_14")).isEqualTo(100.0);
        assertThat(features.number("bb_upper")).isEqualTo(161.33);
        assertThat(features.number("bb_lower")).isEqualTo(137.67);
        assertThat(features.number("atr_14")).isEqualTo(2.0);
        assertThat(features.number("adx_14")).isEqualTo(98.74);
        assertThat(features.number("choppiness_14")).isEqualTo(23.65);
        assertThat(features.number("mfi_14")).isEqualTo(100.0);
        assertThat(features.number("rvol_20")).isEqualTo(1.0);
        assertThat(features.number("stoch_k")).isEqualTo(93.33);
        assertThat(features.number("roc_10")).isEqualTo(6.71);
        assertThat(features.number("dist_52w_high_pct")).isEqualTo(-0.62);
    }

    @Test
    void usesPythonHalfEvenRoundingForExactTies() {
        ArrayNode history = candles(50);
        for (int index = 0; index < history.size(); index++) {
            ObjectNode candle = (ObjectNode) history.get(index);
            candle.put("open", "100.125");
            candle.put("high", "100.125");
            candle.put("low", "100.125");
            candle.put("close", "100.125");
        }

        assertThat(calculator.calculate(history, null).get("last_price"))
            .isEqualTo(100.12);
    }

    @Test
    void sameDayLiveQuoteReplacesHistoryInsteadOfAddingAnotherBar() throws Exception {
        JsonNode candles = candles(49);
        ObjectNode quote = mapper.createObjectNode();
        quote.put("last_price", 101.0);
        quote.put("volume", 100_000);
        quote.put("timestamp", candles.get(48).path("trade_date").asText()
            + "T12:00:00+05:30");
        quote.set("ohlc", mapper.createObjectNode()
            .put("open", 100.0)
            .put("high", 102.0)
            .put("low", 99.0)
            .put("close", 100.0));

        assertThat(calculator.calculate(candles, quote)).isEmpty();
    }

    @Test
    void liveQuoteOnALaterDateAddsOneUsableBar() {
        JsonNode candles = candles(49);
        ObjectNode quote = mapper.createObjectNode();
        quote.put("last_price", 101.0);
        quote.put("volume", 100_000);
        quote.put("timestamp", "2025-04-01T12:00:00+05:30");
        quote.set("ohlc", mapper.createObjectNode()
            .put("open", 100.0)
            .put("high", 102.0)
            .put("low", 99.0)
            .put("close", 100.0));

        assertThat(calculator.calculate(candles, quote))
            .containsEntry("last_price", 101.0);
    }

    @Test
    void usesUpstoxAveragePriceAsThePythonStageOneVwap() {
        ObjectNode quote = mapper.createObjectNode();
        quote.put("last_price", 100.0);
        quote.put("average_price", 90.0);

        assertThat(calculator.calculate(candles(260), quote))
            .containsEntry("vwap", 90.0);
    }

    private MapView calculate(int count, JsonNode quote) {
        return new MapView(calculator.calculate(candles(count), quote));
    }

    private ArrayNode candles(int count) {
        ArrayNode result = mapper.createArrayNode();
        LocalDate first = LocalDate.parse("2025-01-01");
        for (int index = 0; index < count; index++) {
            result.add(mapper.createObjectNode()
                .put("trade_date", first.plusDays(index).toString())
                .put("open", "100")
                .put("high", "100")
                .put("low", "100")
                .put("close", "100")
                .put("volume", "100000"));
        }
        return result;
    }

    private ArrayNode risingCandles(int count) {
        ArrayNode result = mapper.createArrayNode();
        LocalDate first = LocalDate.parse("2025-01-01");
        for (int index = 0; index < count; index++) {
            double close = 100 + index;
            result.add(mapper.createObjectNode()
                .put("trade_date", first.plusDays(index).toString())
                .put("open", close)
                .put("high", close + 1)
                .put("low", close - 1)
                .put("close", close)
                .put("volume", 1_000));
        }
        return result;
    }

    private record MapView(java.util.Map<String, Object> map) {
        private Double number(String key) {
            Object value = map.get(key);
            return value instanceof Number number ? number.doubleValue() : null;
        }
    }
}
