package com.investiq.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.marketdata.service.MarketDataNormalizer;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.Collections;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class MarketDataNormalizerTests {
    private final MarketDataNormalizer normalizer = new MarketDataNormalizer();

    @Test
    void normalizesQuoteNullsDepthAndFourDecimalSpread() {
        var quote = normalizer.normalizeQuote(
            "nse_eq:INE000A01001",
            Map.of(
                "last_price", "101.5",
                "ohlc", Map.of("open", "99", "close", "100"),
                "volume", "50",
                "average_price", "100.25",
                "depth", Map.of(
                    "buy", List.of(Map.of("price", "101", "quantity", "12", "orders", "2")),
                    "sell", List.of(Map.of("price", "102", "quantity", "9", "orders", "1"))
                ),
                "lower_circuit_limit", "90",
                "upper_circuit_limit", "101.5",
                "timestamp", "2026-11-16T09:15:00+05:30"
            )
        );

        assertThat(quote.instrumentKey()).isEqualTo("NSE_EQ|INE000A01001");
        assertThat(quote.lastPrice()).isEqualByComparingTo("101.5");
        assertThat(quote.high()).isNull();
        assertThat(quote.openInterest()).isZero();
        assertThat(quote.bestAskQuantity()).hasToString("9");
        assertThat(quote.bidAskSpreadPercentage()).isEqualByComparingTo("0.9901");
        assertThat(quote.circuitLocked()).isTrue();
        assertThat(quote.timestamp()).isNotNull();
    }

    @Test
    void preservesPythonBooleanNumberBehaviorForQuotesButSkipsBooleanCandles() {
        var quote = normalizer.normalizeQuote(
            "NSE_EQ|INE000A01001",
            Map.of("last_price", true, "volume", true)
        );
        var candles = normalizer.normalizeDailyCandles(List.of(
            List.of("2026-11-12", true, "104", "98", "102", "1000"),
            List.of("2026-11-11", "99", "103", "97", "100", "900")
        ));

        assertThat(quote.lastPrice()).isEqualByComparingTo("1");
        assertThat(quote.volume()).isEqualTo(java.math.BigInteger.ONE);
        assertThat(candles).hasSize(1);
        assertThat(candles.get(0).tradeDate()).hasToString("2026-11-11");
    }

    @Test
    void normalizesDailyCandlesToAscendingIstDatesAndSkipsInvalidBars() {
        var candles = normalizer.normalizeDailyCandles(List.of(
            List.of("2026-11-12T00:00:00+05:30", "100", "104", "98", "102", "1000"),
            List.of("2026-11-11T00:00:00+05:30", "99", "103", "97", "100", "900"),
            List.of("2026-11-10T00:00:00+05:30", "100", "99", "97", "98", "900")
        ));

        assertThat(candles).hasSize(2);
        assertThat(candles.get(0).tradeDate()).hasToString("2026-11-11");
        assertThat(candles.get(1).tradeDate()).hasToString("2026-11-12");
        assertThat(candles.get(0).volume()).hasToString("900");
    }

    @Test
    void validatesInstrumentKeysAndRejectsMalformedCandleDates() {
        assertThatThrownBy(() -> normalizer.canonicalInstrumentKey("NSE_FO|CONTRACT"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> normalizer.normalizeDailyCandles(List.of(
            List.of("not-a-date", "1", "2", "1", "2", "10")
        ))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void normalizesYahooChartEpochTimestampsAndNullColumnsLikePython() {
        long firstTimestamp = java.time.Instant.parse("2026-11-16T00:00:00Z").getEpochSecond();
        long secondTimestamp = java.time.Instant.parse("2026-11-17T00:00:00Z").getEpochSecond();
        Map<String, Object> payload = Map.of(
            "chart", Map.of(
                "result", List.of(Map.of(
                    "timestamp", List.of(firstTimestamp, secondTimestamp),
                    "indicators", Map.of(
                        "quote", List.of(Map.of(
                            "close", Arrays.asList(10.5, null),
                            "open", List.of(10.0),
                            "volume", List.of(1000)
                        ))
                    )
                ))
            )
        );

        var candles = normalizer.normalizeYahooChart(payload);

        assertThat(candles).hasSize(1);
        assertThat(candles.get(0).tradeDate()).hasToString("2026-11-16");
        assertThat(candles.get(0).close()).isEqualByComparingTo("10.5");
        assertThat(candles.get(0).open()).isNull();
        assertThat(candles.get(0).volume()).isNull();
    }

    @Test
    void matchesThePythonPublicChartSixtyBarFixture() {
        List<Long> timestamps = LongStream.range(0, 60)
            .map(day -> 1_700_000_000L + day * 86_400L)
            .boxed()
            .toList();
        Map<String, Object> payload = Map.of(
            "chart", Map.of(
                "result", List.of(Map.of(
                    "timestamp", timestamps,
                    "indicators", Map.of(
                        "quote", List.of(Map.of(
                            "open", Collections.nCopies(60, 100.0),
                            "high", Collections.nCopies(60, 101.0),
                            "low", Collections.nCopies(60, 99.0),
                            "close", Collections.nCopies(60, 100.0),
                            "volume", Collections.nCopies(60, 120_000)
                        ))
                    )
                ))
            )
        );

        var candles = normalizer.normalizeYahooChart(payload);

        assertThat(candles).hasSize(60);
        assertThat(candles.get(59).close()).isEqualByComparingTo("100");
        assertThat(candles.get(59).volume()).isEqualByComparingTo("120000");
    }
}
