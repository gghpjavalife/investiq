package com.investiq.marketdata.service;

import com.investiq.marketdata.model.Instrument;
import com.investiq.marketdata.model.MarketQuote;
import com.investiq.marketdata.model.OhlcvBar;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

@Component
public class MarketDataNormalizer {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    public String canonicalInstrumentKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Instrument key must not be blank.");
        }
        String key = value.trim().toUpperCase(Locale.ROOT).replace(':', '|');
        int separator = key.indexOf('|');
        if (separator <= 0
            || separator == key.length() - 1
            || !(key.startsWith("NSE_EQ|") || key.startsWith("BSE_EQ|"))) {
            throw new IllegalArgumentException("Instrument key must identify an NSE/BSE equity.");
        }
        return key;
    }

    public MarketQuote normalizeQuote(String instrumentKey, Map<String, Object> raw) {
        Map<String, Object> ohlc = map(raw.get("ohlc"));
        Map<String, Object> depth = map(raw.get("depth"));
        Map<String, Object> bid = firstMap(depth.get("buy"));
        Map<String, Object> ask = firstMap(depth.get("sell"));
        BigDecimal bestBid = finiteDecimal(bid.get("price"));
        BigDecimal bestAsk = finiteDecimal(ask.get("price"));
        BigDecimal spread = null;
        if (bestBid != null
            && bestAsk != null
            && bestBid.signum() > 0
            && bestAsk.compareTo(bestBid) >= 0) {
            spread = bestAsk.subtract(bestBid)
                .multiply(BigDecimal.valueOf(100))
                .divide(bestBid, 4, RoundingMode.HALF_EVEN);
        }

        BigDecimal lastPrice = finiteDecimal(raw.get("last_price"));
        BigDecimal lowerCircuit = finiteDecimal(raw.get("lower_circuit_limit"));
        BigDecimal upperCircuit = finiteDecimal(raw.get("upper_circuit_limit"));
        boolean circuitLocked = lastPrice != null
            && ((upperCircuit != null
                    && upperCircuit.signum() > 0
                    && lastPrice.compareTo(upperCircuit) >= 0)
                || (lowerCircuit != null
                    && lowerCircuit.signum() > 0
                    && lastPrice.compareTo(lowerCircuit) <= 0));
        Object rawTimestamp = raw.get("timestamp");
        if (rawTimestamp == null || rawTimestamp.toString().isBlank()) {
            rawTimestamp = raw.get("last_trade_time");
        }
        String providerTimestamp = rawTimestamp == null ? null : rawTimestamp.toString();

        return new MarketQuote(
            canonicalInstrumentKey(instrumentKey),
            text(raw.get("symbol")),
            lastPrice,
            finiteDecimal(ohlc.get("open")),
            finiteDecimal(ohlc.get("high")),
            finiteDecimal(ohlc.get("low")),
            finiteDecimal(ohlc.get("close")),
            integerOrZero(raw.get("volume")),
            finiteDecimal(raw.get("average_price")),
            integerOrZero(raw.get("oi")),
            bestBid,
            integerOrZero(bid.get("quantity")),
            integerOrZero(bid.get("orders")),
            bestAsk,
            integerOrZero(ask.get("quantity")),
            integerOrZero(ask.get("orders")),
            spread,
            lowerCircuit,
            upperCircuit,
            circuitLocked,
            providerTimestamp,
            parseInstant(rawTimestamp)
        );
    }

    public List<OhlcvBar> normalizeDailyCandles(List<?> rows) {
        if (rows == null) {
            throw new IllegalArgumentException("Historical response must contain a candle list.");
        }
        Map<LocalDate, OhlcvBar> byDate = new TreeMap<>();
        for (Object row : rows) {
            List<?> values = rowValues(row);
            if (values == null || values.size() < 6) {
                continue;
            }
            if (values.subList(1, 6).stream().anyMatch(Boolean.class::isInstance)) {
                continue;
            }
            LocalDate date = parseTradingDate(values.get(0));
            BigDecimal open = finiteDecimal(values.get(1));
            BigDecimal high = finiteDecimal(values.get(2));
            BigDecimal low = finiteDecimal(values.get(3));
            BigDecimal close = finiteDecimal(values.get(4));
            BigDecimal volume = finiteDecimal(values.get(5));
            if (open == null || high == null || low == null || close == null || volume == null) {
                continue;
            }
            if (open.signum() <= 0
                || high.signum() <= 0
                || low.signum() <= 0
                || close.signum() <= 0
                || low.compareTo(open.min(close)) > 0
                || high.compareTo(open.max(close)) < 0
                || volume.signum() < 0
                || volume.stripTrailingZeros().scale() > 0) {
                continue;
            }
            byDate.put(date, new OhlcvBar(
                date,
                open,
                high,
                low,
                close,
                volume.setScale(0, RoundingMode.UNNECESSARY)
            ));
        }
        return List.copyOf(byDate.values());
    }

    public List<OhlcvBar> normalizeYahooChart(Map<String, Object> payload) {
        Map<String, Object> chart = map(payload.get("chart"));
        List<?> results = list(chart.get("result"));
        if (results.isEmpty() || !(results.get(0) instanceof Map<?, ?> firstResult)) {
            throw new IllegalArgumentException("Public chart response contains no daily history.");
        }
        Map<String, Object> result = map(firstResult);
        List<?> timestamps = list(result.get("timestamp"));
        Map<String, Object> indicators = map(result.get("indicators"));
        List<?> quoteSets = list(indicators.get("quote"));
        if (timestamps.isEmpty()
            || quoteSets.isEmpty()
            || !(quoteSets.get(0) instanceof Map<?, ?> firstQuote)) {
            throw new IllegalArgumentException("Public chart response contains no daily prices.");
        }
        for (Object timestamp : timestamps) {
            if (!(timestamp instanceof Number number)
                || !Double.isFinite(number.doubleValue())) {
                throw new IllegalArgumentException("Public chart response contains an invalid timestamp.");
            }
        }
        Map<String, Object> quote = map(firstQuote);
        List<?> opens = alignedValues(quote.get("open"), timestamps.size());
        List<?> highs = alignedValues(quote.get("high"), timestamps.size());
        List<?> lows = alignedValues(quote.get("low"), timestamps.size());
        List<?> closes = alignedValues(quote.get("close"), timestamps.size());
        List<?> volumes = alignedValues(quote.get("volume"), timestamps.size());
        List<OhlcvBar> normalized = new ArrayList<>();
        for (int index = 0; index < timestamps.size(); index++) {
            BigDecimal close = finiteDecimal(closes.get(index));
            if (close == null) {
                continue;
            }
            normalized.add(new OhlcvBar(
                yahooTimestamp(timestamps.get(index)).atZone(IST).toLocalDate(),
                finiteDecimal(opens.get(index)),
                finiteDecimal(highs.get(index)),
                finiteDecimal(lows.get(index)),
                close,
                finiteDecimal(volumes.get(index))
            ));
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Public chart response contains no usable prices.");
        }
        return List.copyOf(normalized);
    }

    public Instrument normalizeInstrument(Map<String, Object> raw) {
        String key = canonicalInstrumentKey(text(raw.get("instrument_key")));
        String symbol = text(raw.get("symbol"));
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Instrument symbol must not be blank.");
        }
        String segment = key.substring(0, key.indexOf('|'));
        return new Instrument(
            key,
            symbol.trim().toUpperCase(Locale.ROOT),
            segment.equals("BSE_EQ") ? "BSE" : "NSE",
            text(raw.get("name")),
            text(raw.get("currency")),
            !Boolean.FALSE.equals(raw.get("is_active"))
        );
    }

    private List<?> rowValues(Object row) {
        if (row instanceof List<?> values) {
            return values;
        }
        if (row instanceof Map<?, ?> values) {
            Object date = values.containsKey("trade_date")
                ? values.get("trade_date")
                : values.containsKey("date") ? values.get("date") : values.get("timestamp");
            List<Object> columns = new ArrayList<>();
            columns.add(date);
            columns.add(values.get("open"));
            columns.add(values.get("high"));
            columns.add(values.get("low"));
            columns.add(values.get("close"));
            columns.add(values.get("volume"));
            return columns;
        }
        return null;
    }

    private List<?> list(Object value) {
        return value instanceof List<?> values ? values : List.of();
    }

    private List<?> alignedValues(Object value, int expectedSize) {
        List<?> values = list(value);
        return values.size() == expectedSize
            ? values
            : Collections.nCopies(expectedSize, null);
    }

    private Instant yahooTimestamp(Object value) {
        BigDecimal epochSeconds = finiteDecimal(value);
        if (epochSeconds == null) {
            throw new IllegalArgumentException("Public chart response contains an invalid timestamp.");
        }
        BigDecimal wholeSeconds = epochSeconds.setScale(0, RoundingMode.FLOOR);
        long seconds;
        try {
            seconds = wholeSeconds.longValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Public chart timestamp is out of range.", exception);
        }
        long nanos = epochSeconds.subtract(wholeSeconds)
            .movePointRight(9)
            .longValue();
        return Instant.ofEpochSecond(seconds, nanos);
    }

    private LocalDate parseTradingDate(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof Instant instant) {
            return instant.atZone(IST).toLocalDate();
        }
        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.atZoneSameInstant(IST).toLocalDate();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.atZone(IST).toLocalDate();
        }
        if (value instanceof String text && !text.isBlank()) {
            String normalized = text.trim();
            try {
                return Instant.parse(normalized).atZone(IST).toLocalDate();
            } catch (DateTimeParseException ignored) {
                try {
                    return OffsetDateTime.parse(normalized).atZoneSameInstant(IST).toLocalDate();
                } catch (DateTimeParseException ignoredOffset) {
                    try {
                        return LocalDateTime.parse(normalized).atZone(IST).toLocalDate();
                    } catch (DateTimeParseException ignoredLocal) {
                        try {
                            return LocalDate.parse(normalized);
                        } catch (DateTimeParseException error) {
                            throw new IllegalArgumentException(
                                "Historical candle has an invalid timestamp.",
                                error
                            );
                        }
                    }
                }
            }
        }
        throw new IllegalArgumentException("Historical candle is missing a valid timestamp.");
    }

    private Instant parseInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.toInstant();
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.atZone(IST).toInstant();
        }
        if (value instanceof String text && !text.isBlank()) {
            String normalized = text.trim();
            try {
                return Instant.parse(normalized);
            } catch (DateTimeParseException ignored) {
                try {
                    return OffsetDateTime.parse(normalized).toInstant();
                } catch (DateTimeParseException ignoredOffset) {
                    try {
                        return LocalDateTime.parse(normalized).atZone(IST).toInstant();
                    } catch (DateTimeParseException ignoredLocal) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private BigDecimal finiteDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean booleanValue) {
            return booleanValue ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        try {
            double number = Double.parseDouble(value.toString().trim());
            return Double.isFinite(number) ? BigDecimal.valueOf(number) : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigInteger integerOrZero(Object value) {
        BigDecimal number = finiteDecimal(value);
        return number == null ? BigInteger.ZERO : number.toBigInteger();
    }

    private String text(Object value) {
        return value == null ? null : value.toString();
    }

    private Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> source)) {
            return Map.of();
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        source.forEach((key, item) -> {
            if (key instanceof String stringKey) {
                result.put(stringKey, item);
            }
        });
        return result;
    }

    private Map<String, Object> firstMap(Object value) {
        if (value instanceof List<?> rows) {
            return rows.isEmpty() ? Map.of() : map(rows.get(0));
        }
        return map(value);
    }
}
