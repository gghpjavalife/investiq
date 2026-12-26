package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public final class EquityCandleHistory {
    private static final String[] OHLCV_FIELDS = {"open", "high", "low", "close", "volume"};

    private EquityCandleHistory() {
    }

    public static ArrayNode mergeByTradeDate(
        ObjectMapper objectMapper,
        JsonNode previous,
        JsonNode incoming
    ) {
        return mergeInPriorityOrder(objectMapper, previous, incoming);
    }

    public static ArrayNode mergePreservingExistingByTradeDate(
        ObjectMapper objectMapper,
        JsonNode existing,
        JsonNode incoming
    ) {
        return mergeInPriorityOrder(objectMapper, incoming, existing);
    }

    private static ArrayNode mergeInPriorityOrder(
        ObjectMapper objectMapper,
        JsonNode lowerPriority,
        JsonNode higherPriority
    ) {
        TreeMap<LocalDate, JsonNode> byDate = new TreeMap<>();
        addCandles(byDate, lowerPriority);
        addCandles(byDate, higherPriority);
        ArrayNode merged = objectMapper.createArrayNode();
        byDate.values().forEach(candle -> merged.add(candle.deepCopy()));
        return merged;
    }

    public static ArrayNode onlyDatesNotIn(
        ObjectMapper objectMapper,
        JsonNode source,
        JsonNode excluded
    ) {
        Set<LocalDate> excludedDates = dates(excluded);
        ArrayNode result = objectMapper.createArrayNode();
        TreeMap<LocalDate, JsonNode> sourceByDate = new TreeMap<>();
        addCandles(sourceByDate, source);
        sourceByDate.forEach((date, candle) -> {
            if (!excludedDates.contains(date)) {
                result.add(candle.deepCopy());
            }
        });
        return result;
    }

    public static Set<LocalDate> conflictingDates(JsonNode first, JsonNode second) {
        Map<LocalDate, JsonNode> firstByDate = indexed(first);
        Map<LocalDate, JsonNode> secondByDate = indexed(second);
        Set<LocalDate> conflicts = new TreeSet<>();
        firstByDate.forEach((date, firstCandle) -> {
            JsonNode secondCandle = secondByDate.get(date);
            if (secondCandle != null && !sameOhlcv(firstCandle, secondCandle)) {
                conflicts.add(date);
            }
        });
        return Set.copyOf(conflicts);
    }

    public static void requireValidDates(JsonNode candles, String source) {
        if (candles == null || candles.isNull()) {
            return;
        }
        if (!candles.isArray()) {
            throw new IllegalStateException(source + " history is not a JSON array.");
        }
        Map<LocalDate, JsonNode> seen = new TreeMap<>();
        for (JsonNode candle : candles) {
            LocalDate date = parseDate(candle.path("trade_date").asText());
            if (date == null) {
                throw new IllegalStateException(
                    source + " history contains a candle without a valid trade_date."
                );
            }
            JsonNode previous = seen.putIfAbsent(date, candle);
            if (previous != null && !sameOhlcv(previous, candle)) {
                throw new IllegalStateException(
                    source + " history contains conflicting candles for " + date + "."
                );
            }
        }
    }

    private static Map<LocalDate, JsonNode> indexed(JsonNode candles) {
        TreeMap<LocalDate, JsonNode> byDate = new TreeMap<>();
        addCandles(byDate, candles);
        return byDate;
    }

    private static Set<LocalDate> dates(JsonNode candles) {
        return Set.copyOf(indexed(candles).keySet());
    }

    private static void addCandles(
        Map<LocalDate, JsonNode> byDate,
        JsonNode candles
    ) {
        if (candles == null || !candles.isArray()) {
            return;
        }
        for (JsonNode candle : candles) {
            LocalDate date = parseDate(candle.path("trade_date").asText());
            if (date != null) {
                byDate.put(date, candle);
            }
        }
    }

    private static boolean sameOhlcv(JsonNode left, JsonNode right) {
        for (String field : OHLCV_FIELDS) {
            JsonNode leftValue = left.path(field);
            JsonNode rightValue = right.path(field);
            if (leftValue.isMissingNode() || leftValue.isNull()
                || rightValue.isMissingNode() || rightValue.isNull()) {
                if (leftValue.isMissingNode() != rightValue.isMissingNode()
                    || leftValue.isNull() != rightValue.isNull()) {
                    return false;
                }
                continue;
            }
            if (!sameDecimalOrText(leftValue.asText(), rightValue.asText())) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameDecimalOrText(String left, String right) {
        try {
            return new BigDecimal(left).compareTo(new BigDecimal(right)) == 0;
        } catch (NumberFormatException exception) {
            return left.equals(right);
        }
    }

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
