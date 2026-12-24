package com.investiq.brokers.service;

import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.portfolio.model.HoldingInput;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

final class BrokerPayloads {
    private BrokerPayloads() {
    }

    static Map<?, ?> map(Object value, String description) {
        if (value instanceof Map<?, ?> result) {
            return result;
        }
        throw new BrokerDataException("Broker returned an invalid " + description + " response.");
    }

    static List<?> list(Object value, String description) {
        Object rows = value;
        if (rows instanceof Map<?, ?> wrapped && wrapped.containsKey("data")) {
            rows = wrapped.get("data");
        }
        if (rows instanceof List<?> result) {
            return result;
        }
        throw new BrokerDataException("Broker returned an invalid " + description + " response.");
    }

    static List<?> nestedList(Object value, String key, String description) {
        Map<?, ?> map = map(value, description);
        Object rows = map.get(key);
        return rows == null ? List.of() : list(rows, description);
    }

    static Object first(Map<?, ?> row, String... names) {
        for (String name : names) {
            if (row.containsKey(name) && row.get(name) != null) {
                return row.get(name);
            }
        }
        return null;
    }

    static String text(Map<?, ?> row, String... names) {
        Object value = first(row, names);
        return value == null ? "" : value.toString().trim();
    }

    static BigDecimal number(Object value, String field) {
        if (value == null || value.toString().isBlank()) {
            throw new BrokerDataException("Broker returned an invalid " + field + ".");
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException exception) {
            throw new BrokerDataException("Broker returned an invalid " + field + ".");
        }
    }

    static BigDecimal optionalNumber(Map<?, ?> row, String field) {
        Object value = row.get(field);
        return value == null ? null : number(value, field);
    }

    static BigDecimal numberOrZero(Object value, String field) {
        return value == null ? BigDecimal.ZERO : number(value, field);
    }

    static HoldingInput holding(
        String symbol,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice
    ) {
        return holding(symbol, quantity, averageCost, marketPrice, null);
    }

    static HoldingInput holding(
        String symbol,
        BigDecimal quantity,
        BigDecimal averageCost,
        BigDecimal marketPrice,
        String exchange
    ) {
        String normalizedSymbol = symbol.trim().toUpperCase(java.util.Locale.ROOT)
            .replaceFirst("-EQ$", "");
        if (normalizedSymbol.isBlank()) {
            throw new BrokerDataException("Broker returned a position without a ticker.");
        }
        if (averageCost.signum() < 0 || marketPrice.signum() <= 0) {
            throw new BrokerDataException("Broker returned invalid position pricing data.");
        }
        return new HoldingInput(
            normalizedSymbol,
            "Equity",
            quantity,
            averageCost,
            marketPrice,
            normalizeExchange(exchange)
        );
    }

    static String exchange(Map<?, ?> row) {
        String exchange = normalizeExchange(text(
            row, "exchange", "exchangeSegment", "exchange_segment"
        ));
        if (exchange != null) {
            return exchange;
        }
        String instrumentKey = text(
            row, "instrument_token", "instrumentToken", "instrument_key", "instrumentKey"
        ).toUpperCase(java.util.Locale.ROOT);
        if (instrumentKey.startsWith("NSE_EQ|")) {
            return "NSE";
        }
        if (instrumentKey.startsWith("BSE_EQ|")) {
            return "BSE";
        }
        return null;
    }

    private static String normalizeExchange(String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return null;
        }
        String normalized = exchange.trim().toUpperCase(java.util.Locale.ROOT);
        if (normalized.equals("NSE") || normalized.startsWith("NSE_")) {
            return "NSE";
        }
        if (normalized.equals("BSE") || normalized.startsWith("BSE_")) {
            return "BSE";
        }
        return null;
    }

    static boolean isNse(Map<?, ?> row) {
        String exchange = text(row, "exchange", "exchangeSegment", "exchange_segment");
        return exchange.equalsIgnoreCase("NSE")
            || exchange.equalsIgnoreCase("NSE_EQ");
    }
}
