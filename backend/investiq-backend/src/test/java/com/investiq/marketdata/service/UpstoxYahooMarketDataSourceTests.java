package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpHeaders;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpClient.Version;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.zip.GZIPOutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class UpstoxYahooMarketDataSourceTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void quotesLargeUniverseInBoundedBatchesAndKeepsResults() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<Integer> largestBatch = new AtomicReference<>(0);
        server.createContext("/v2/market-quote/quotes", exchange -> {
            requests.incrementAndGet();
            String query = exchange.getRequestURI().getRawQuery();
            String encodedKeys = query.substring(query.indexOf('=') + 1);
            String decodedKeys = URLDecoder.decode(encodedKeys, java.nio.charset.StandardCharsets.UTF_8);
            int count = decodedKeys.split(",", -1).length;
            largestBatch.updateAndGet(current -> Math.max(current, count));
            String[] keys = decodedKeys.split(",");
            ObjectNode root = mapper.createObjectNode();
            ObjectNode data = root.putObject("data");
            for (String key : keys) {
                data.putObject(key).put("instrument_token", key).put("last_price", 1);
            }
            respond(exchange, 200, root.toString());
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            List<MarketDataInstrument> instruments = new java.util.ArrayList<>();
            for (int index = 0; index < 101; index++) {
                instruments.add(new MarketDataInstrument(
                    "NSE_EQ|INE" + index,
                    "S" + index,
                    "NSE",
                    "XNSE",
                    "{}",
                    "{}"
                ));
            }

            List<MarketDataPipelineRecord> records = source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                instruments,
                null,
                null
            );
            assertThat(requests.get()).isEqualTo(3);
            assertThat(largestBatch.get()).isLessThanOrEqualTo(50);
            assertThat(records).isNotEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void thirtyTargetedQuotesUseOneExistingUpstoxRequest() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/v2/market-quote/quotes", exchange -> {
            requests.incrementAndGet();
            String query = exchange.getRequestURI().getRawQuery();
            String decodedKeys = URLDecoder.decode(
                query.substring(query.indexOf('=') + 1),
                java.nio.charset.StandardCharsets.UTF_8
            );
            ObjectNode root = mapper.createObjectNode();
            ObjectNode data = root.putObject("data");
            for (String key : decodedKeys.split(",", -1)) {
                data.putObject(key).put("instrument_token", key).put("last_price", 1);
            }
            respond(exchange, 200, root.toString());
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            List<MarketDataInstrument> instruments = new java.util.ArrayList<>();
            for (int index = 0; index < 30; index++) {
                String key = "NSE_EQ|PROVIDER" + index;
                instruments.add(new MarketDataInstrument(
                    key,
                    "S" + index,
                    "NSE",
                    "XNSE",
                    "{}",
                    "{}"
                ));
            }

            List<MarketDataPipelineRecord> records = source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                instruments,
                null,
                null
            );

            assertThat(requests.get()).isEqualTo(1);
            assertThat(records).hasSize(30);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void quote414RemainsAProviderFailure() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/market-quote/quotes", exchange ->
            respond(exchange, 414, "{\"error\":{\"code\":\"URI_TOO_LONG\",\"message\":\"URL too long\"}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                List.of(instrument("XNSE", "NSE", "QUOTE")),
                null,
                null
            ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 414");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void quotesUseProviderKeysAndPreserveInvestiqKeys() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestedKeys = new AtomicReference<>();
        server.createContext("/v2/market-quote/quotes", exchange -> {
            String rawQuery = exchange.getRequestURI().getRawQuery();
            requestedKeys.set(URLDecoder.decode(
                rawQuery.substring(rawQuery.indexOf('=') + 1),
                java.nio.charset.StandardCharsets.UTF_8
            ));
            respond(exchange, 200,
                "{\"data\":{\"NSE_EQ|PROVIDER1\":{\"instrument_token\":\"NSE_EQ|PROVIDER1\","
                    + "\"last_price\":10}}}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument instrument = new MarketDataInstrument(
                "XNSE|LEGACY_GGHP:opaque",
                "EXAMPLE",
                "NSE",
                "XNSE",
                "{}",
                "{\"upstox_instrument_key\":\"NSE_EQ|PROVIDER1\"}"
            );

            List<MarketDataPipelineRecord> records = source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                List.of(instrument),
                null,
                null
            );
            assertThat(requestedKeys.get()).isEqualTo("NSE_EQ|PROVIDER1");
            assertThat(records).hasSize(1);
            assertThat(records.get(0).instrumentKey()).isEqualTo("XNSE|LEGACY_GGHP:opaque");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void quotesMapProviderResponseByDataKeyWhenInstrumentTokenIsMissing() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/market-quote/quotes", exchange ->
            respond(exchange, 200,
                "{\"data\":{\"NSE_EQ|PROVIDER1\":{\"last_price\":10}}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument instrument = new MarketDataInstrument(
                "XNSE|LEGACY_GGHP:opaque",
                "EXAMPLE",
                "NSE",
                "XNSE",
                "{}",
                "{\"upstox_instrument_key\":\"NSE_EQ|PROVIDER1\"}"
            );

            List<MarketDataPipelineRecord> records = source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                List.of(instrument),
                null,
                null
            );

            assertThat(records).hasSize(1);
            assertThat(records.get(0).instrumentKey()).isEqualTo("XNSE|LEGACY_GGHP:opaque");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void historyUsesProviderInstrumentKeyAndIncludesSanitizedRequestContextOn400()
        throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestedPath = new AtomicReference<>();
        server.createContext("/v2/historical-candle/", exchange -> {
            requestedPath.set(exchange.getRequestURI().getPath());
            respond(exchange, 400,
                "{\"error\":{\"code\":\"UDAPI1001\",\"message\":\"Instrument key is invalid\"}}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument legacyIdentity = new MarketDataInstrument(
                "XNSE|LEGACY_GGHP:opaque",
                "EXAMPLE",
                "NSE",
                "XNSE",
                "{}",
                "{\"upstox_instrument_key\":\"NSE_EQ|INE123\"}"
            );

            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(legacyIdentity),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageContaining("instrument_key=NSE_EQ")
                .hasMessageContaining("from=2025-01-01")
                .hasMessageContaining("to=2026-01-01");
            assertThat(requestedPath.get()).contains("NSE_EQ");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dailyHistoryV3UsesExplicitInclusiveRangeAndNormalizesCandles() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestedPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/v3/historical-candle/", exchange -> {
            requestedPath.set(exchange.getRequestURI().getRawPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200,
                "{\"status\":\"success\",\"data\":{\"candles\":["
                    + "[\"2025-12-03T00:00:00+05:30\",100,120,90,110,2000,0],"
                    + "[\"2025-12-08T00:00:00+05:30\",105,125,100,115,2500,0]"
                    + "]}}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument canonical = new MarketDataInstrument(
                "NSE_EQ|INE123",
                "EXAMPLE",
                "NSE",
                "XNSE",
                "{}",
                "{\"upstox_instrument_key\":\"NSE_EQ|INE123\"}"
            );

            List<MarketDataPipelineRecord> records = source.fetchDailyHistoryV3(
                List.of(canonical),
                LocalDate.parse("2025-12-03"),
                LocalDate.parse("2025-12-08")
            );

            assertThat(requestedPath.get()).isEqualTo(
                "/v3/historical-candle/NSE_EQ%7CINE123/days/1/2025-12-08/2025-12-03"
            );
            assertThat(authorization.get()).isEqualTo("Bearer fixture-token");
            assertThat(records).hasSize(1);
            assertThat(records.get(0).instrumentKey()).isEqualTo("NSE_EQ|INE123");
            assertThat(records.get(0).payload()).hasSize(2);
            assertThat(records.get(0).payload().get(0).path("trade_date").asText())
                .isEqualTo("2025-12-03");
            assertThat(records.get(0).payload().get(1).path("trade_date").asText())
                .isEqualTo("2025-12-08");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dailyHistoryV3RetriesRateLimitedRequests() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/v3/historical-candle/", exchange -> {
            if (requests.incrementAndGet() == 1) {
                exchange.getResponseHeaders().add("Retry-After", "0");
                respond(exchange, 429, "{}");
                return;
            }
            respond(exchange, 200,
                "{\"status\":\"success\",\"data\":{\"candles\":["
                    + "[\"2025-12-03T00:00:00+05:30\",100,120,90,110,2000,0]"
                    + "]}}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument canonical = new MarketDataInstrument(
                "NSE_EQ|INE123",
                "EXAMPLE",
                "NSE",
                "XNSE",
                "{}",
                "{}"
            );

            var records = source.fetchDailyHistoryV3(
                List.of(canonical),
                LocalDate.parse("2025-12-03"),
                LocalDate.parse("2025-12-08")
            );

            assertThat(requests).hasValue(2);
            assertThat(records).hasSize(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void dailyHistoryV3OnceMakesOneAttemptForRateLimitAndServerErrors() throws Exception {
        for (int status : List.of(429, 503)) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            AtomicInteger requests = new AtomicInteger();
            server.createContext("/v3/historical-candle/", exchange -> {
                requests.incrementAndGet();
                respond(exchange, status, "{}");
            });
            server.start();
            try {
                UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                    mapper,
                    HttpClient.newHttpClient(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "http://chart.test",
                    "fixture-token",
                    new NoopYahooGateway()
                );
                MarketDataInstrument canonical = new MarketDataInstrument(
                    "NSE_EQ|INE123",
                    "EXAMPLE",
                    "NSE",
                    "XNSE",
                    "{}",
                    "{}"
                );

                assertThatThrownBy(() -> source.fetchDailyHistoryV3Once(
                    List.of(canonical),
                    LocalDate.parse("2025-12-03"),
                    LocalDate.parse("2025-12-08")
                ))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(NoHistoryAvailableException.class)
                    .hasMessageContaining("HTTP " + status);
                assertThat(requests).hasValue(1);
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void dailyHistoryV3OnceMakesOneAttemptForIoAndTimeoutFailures() {
        for (IOException failure : List.of(
            new IOException("synthetic IO failure"),
            new HttpTimeoutException("synthetic timeout")
        )) {
            AtomicInteger attempts = new AtomicInteger();
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                failingHttpClient(failure, attempts),
                "http://upstox.test",
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );

            assertThatThrownBy(() -> source.fetchDailyHistoryV3Once(
                List.of(instrument("XNSE", "NSE", "NO_RETRY")),
                LocalDate.parse("2025-12-03"),
                LocalDate.parse("2025-12-08")
            ))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(RetryableMarketDataException.class)
                .isNotInstanceOf(NoHistoryAvailableException.class);
            assertThat(attempts).hasValue(1);
        }
    }

    @Test
    void dailyHistoryV3RejectsUnsupportedDateRangesBeforeRequest() {
        UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
            mapper,
            HttpClient.newHttpClient(),
            "http://127.0.0.1:1",
            "http://chart.test",
            "fixture-token",
            new NoopYahooGateway()
        );
        MarketDataInstrument canonical = new MarketDataInstrument(
            "NSE_EQ|INE123",
            "EXAMPLE",
            "NSE",
            "XNSE",
            "{}",
            "{\"upstox_instrument_key\":\"NSE_EQ|INE123\"}"
        );

        assertThatThrownBy(() -> source.fetchDailyHistoryV3(
            List.of(canonical),
            LocalDate.parse("1999-12-31"),
            LocalDate.parse("2000-01-01")
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("2000-01-01");
        assertThatThrownBy(() -> source.fetchDailyHistoryV3(
            List.of(canonical),
            LocalDate.parse("2015-12-07"),
            LocalDate.parse("2025-12-08")
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ten years");
    }

    @Test
    void missingProviderKeyIsProviderMappingUnavailable() {
        UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
            mapper,
            HttpClient.newHttpClient(),
            "https://upstox.test",
            "https://chart.test",
            "fixture-token",
            new NoopYahooGateway()
        );
        MarketDataInstrument missingProviderKey = new MarketDataInstrument(
            "XNSE|LEGACY_GGHP:opaque",
            "INE0000000001",
            "NSE",
            "XNSE",
            "{}",
            "{}"
        );

        assertThatThrownBy(() -> source.fetch(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            List.of(missingProviderKey),
            LocalDate.parse("2025-01-01"),
            LocalDate.parse("2026-01-01")
        ))
            .isInstanceOf(ProviderMappingUnavailableException.class)
            .satisfies(failure -> assertThat(
                ((ProviderMappingUnavailableException) failure).instrumentKey()
            ).isEqualTo("XNSE|LEGACY_GGHP:opaque"));
    }

    @Test
    void mixedProviderMappingsReportUnavailableWithoutBlockingValidQuotes() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestedKeys = new AtomicReference<>();
        server.createContext("/v2/market-quote/quotes", exchange -> {
            String rawQuery = exchange.getRequestURI().getRawQuery();
            requestedKeys.set(URLDecoder.decode(
                rawQuery.substring(rawQuery.indexOf('=') + 1),
                java.nio.charset.StandardCharsets.UTF_8
            ));
            respond(exchange, 200,
                "{\"data\":{\"NSE_EQ|VALID\":{\"instrument_token\":\"NSE_EQ|VALID\","
                    + "\"last_price\":10}}}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument valid = new MarketDataInstrument(
                "NSE_EQ|VALID",
                "VALID",
                "NSE",
                "XNSE",
                "{}",
                "{\"upstox_instrument_key\":\"NSE_EQ|VALID\"}"
            );
            MarketDataInstrument unavailable = new MarketDataInstrument(
                "XNSE|LEGACY_GGHP:opaque",
                "LEGACY",
                "NSE",
                "XNSE",
                "{}",
                "{}"
            );

            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_QUOTES,
                List.of(valid, unavailable),
                null,
                null
            ))
                .isInstanceOf(ProviderMappingUnavailableException.class)
                .satisfies(failure -> {
                    ProviderMappingUnavailableException mapping =
                        (ProviderMappingUnavailableException) failure;
                    assertThat(mapping.instrumentKeys())
                        .containsExactly("XNSE|LEGACY_GGHP:opaque");
                    assertThat(mapping.completedRecords()).hasSize(1);
                });
            assertThat(requestedKeys.get()).isEqualTo("NSE_EQ|VALID");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesSuccessfulEmptyHistoryResponseAsNoHistoryAvailable() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 200,
                "{\"status\":\"success\",\"data\":{\"candles\":[]}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );

            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "EMPTY")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(NoHistoryAvailableException.class)
                .satisfies(failure -> assertThat(
                    ((NoHistoryAvailableException) failure).instrumentKey()
                ).isEqualTo("XNSE|ISIN:INE0000000001"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void malformedHistoryResponseIsNotNoHistoryAvailable() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 200, "{\"status\":\"success\",\"data\":{}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );

            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "MALFORMED")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(NoHistoryAvailableException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void historyAuthenticationFailuresRemainProviderFailures() throws Exception {
        for (int status : List.of(401, 403)) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            int finalStatus = status;
            server.createContext("/v2/historical-candle/", exchange ->
                respond(exchange, finalStatus, "{}"));
            server.start();
            try {
                UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                    mapper,
                    HttpClient.newHttpClient(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "http://chart.test",
                    "fixture-token",
                    new NoopYahooGateway()
                );
                assertThatThrownBy(() -> source.fetch(
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    List.of(instrument("XNSE", "NSE", "AUTH")),
                    LocalDate.parse("2025-01-01"),
                    LocalDate.parse("2026-01-01")
                ))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(NoHistoryAvailableException.class);
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void historyRateLimitRemainsRetryable() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 429, "{}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "LIMIT")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(RetryableMarketDataException.class)
                .isNotInstanceOf(NoHistoryAvailableException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void history400IncludesSanitizedProviderCodeAndMessage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 400,
                "{\"error\":{\"code\":\"UDAPI1001\",\"message\":\"Invalid instrument key\"}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "HIST")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageContaining("provider code: UDAPI1001")
                .hasMessageContaining("message: Invalid instrument key");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void history401And403RemainNonRetryableProviderFailures() throws Exception {
        for (int status : List.of(401, 403)) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            int responseStatus = status;
            server.createContext("/v2/historical-candle/", exchange ->
                respond(exchange, responseStatus,
                    "{\"error\":{\"code\":\"UDAPI" + responseStatus
                        + "\",\"message\":\"Authorization failed\"}}"));
            server.start();
            try {
                UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                    mapper,
                    HttpClient.newHttpClient(),
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "http://chart.test",
                    "fixture-token",
                    new NoopYahooGateway()
                );
                assertThatThrownBy(() -> source.fetch(
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    List.of(instrument("XNSE", "NSE", "AUTH")),
                    LocalDate.parse("2025-01-01"),
                    LocalDate.parse("2026-01-01")
                ))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP " + status)
                    .hasMessageContaining("provider code:");
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void malformedProviderErrorJsonDoesNotExposeRawBody() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 400, "<html>Authorization=Bearer super-secret</html>"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "MALFORMED")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 400")
                .satisfies(failure -> {
                    String message = failure.getMessage();
                    assertThat(message).doesNotContain("super-secret", "<html>", "Bearer");
                });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void providerDiagnosticRedactsSensitiveMessageValues() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/historical-candle/", exchange ->
            respond(exchange, 400,
                "{\"error\":{\"code\":\"UDAPI1\",\"message\":\"Authorization=Bearer super-secret; "
                    + "cookie=session-cookie\"}}"));
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            assertThatThrownBy(() -> source.fetch(
                MarketDataPipelineDataset.EQUITY_HISTORY,
                List.of(instrument("XNSE", "NSE", "REDACT")),
                LocalDate.parse("2025-01-01"),
                LocalDate.parse("2026-01-01")
            ))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(failure -> {
                    String message = failure.getMessage();
                    assertThat(message).doesNotContain("super-secret", "session-cookie", "Bearer");
                });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void historyTimeoutRemainsRetryable() {
        AtomicInteger attempts = new AtomicInteger();
        HttpClient timeoutClient = failingHttpClient(
            new HttpTimeoutException("synthetic timeout"),
            attempts
        );
        UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
            mapper,
            timeoutClient,
            "http://upstox.test",
            "http://chart.test",
            "fixture-token",
            new NoopYahooGateway()
        );

        assertThatThrownBy(() -> source.fetch(
            MarketDataPipelineDataset.EQUITY_HISTORY,
            List.of(instrument("XNSE", "NSE", "TIMEOUT")),
            LocalDate.parse("2025-01-01"),
            LocalDate.parse("2026-01-01")
        ))
            .isInstanceOf(RetryableMarketDataException.class)
            .isNotInstanceOf(NoHistoryAvailableException.class);
        assertThat(attempts).hasValue(3);
    }

    private HttpClient failingHttpClient(IOException failure, AtomicInteger attempts) {
        return new HttpClient() {
            @Override public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
            @Override public Optional<Duration> connectTimeout() { return Optional.empty(); }
            @Override public Redirect followRedirects() { return Redirect.NEVER; }
            @Override public Optional<ProxySelector> proxy() { return Optional.empty(); }
            @Override public SSLContext sslContext() { return null; }
            @Override public SSLParameters sslParameters() { return new SSLParameters(); }
            @Override public Optional<Authenticator> authenticator() { return Optional.empty(); }
            @Override public Version version() { return Version.HTTP_1_1; }
            @Override public Optional<Executor> executor() { return Optional.empty(); }
            @Override public <T> HttpResponse<T> send(
                HttpRequest request, HttpResponse.BodyHandler<T> handler
            ) throws IOException, InterruptedException {
                attempts.incrementAndGet();
                throw failure;
            }
            @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> handler
            ) {
                CompletableFuture<HttpResponse<T>> future = new CompletableFuture<>();
                future.completeExceptionally(failure);
                return future;
            }
            @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> handler,
                PushPromiseHandler<T> pushPromiseHandler
            ) {
                return sendAsync(request, handler);
            }
        };
    }

    @Test
    void mapsCompleteYahooFundamentalsModulesIntoOneProviderOwnedRecord() throws Exception {
        AtomicReference<List<String>> requestedModules = new AtomicReference<>();
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                requestedModules.set(modules);
                return json("""
                    {"quoteSummary":{"result":[{
                      "financialData":{"targetMeanPrice":{"raw":125.25}},
                      "defaultKeyStatistics":{"pegRatio":{"raw":1.3}},
                      "summaryProfile":{"sector":"Technology"},
                      "calendarEvents":{"earnings":{"date":"2026-02-01"}}
                    }]}}
                    """);
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("Fundamentals do not request news.");
            }
        };
        UpstoxYahooMarketDataSource source = source(gateway);

        List<MarketDataPipelineRecord> records = source.fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(instrument("XNSE", "NSE", "ALPHA")),
            null,
            null
        );

        assertThat(records).hasSize(1);
        assertThat(records.get(0).sourceOverride()).isEqualTo("YAHOO_QUERY");
        assertThat(records.get(0).key()).isEqualTo("ALPHA.NS");
        assertThat(records.get(0).payload().path("status").asText()).isEqualTo("OK");
        assertThat(records.get(0).payload().path("financialData")
            .path("targetMeanPrice").path("raw").decimalValue())
            .isEqualByComparingTo("125.25");
        assertThat(records.get(0).payload().path("defaultKeyStatistics")
            .path("pegRatio").path("raw").decimalValue())
            .isEqualByComparingTo("1.3");
        assertThat(requestedModules.get()).containsExactly(
            "financialData",
            "defaultKeyStatistics",
            "summaryProfile",
            "calendarEvents"
        );
    }

    @Test
    void mapsYahooResearchNewsAndAnalystConsensusWithoutDiscardingProviderAvailability()
        throws Exception {
        AtomicReference<Integer> requestedNewsCount = new AtomicReference<>();
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                return json("""
                    {"quoteSummary":{"result":[{
                      "financialData":{
                        "targetMeanPrice":{"raw":125.25},
                        "targetHighPrice":{"raw":150},
                        "targetLowPrice":{"raw":100},
                        "recommendationKey":"buy",
                        "numberOfAnalystOpinions":{"raw":8}
                      },
                      "summaryProfile":{
                        "sector":"Technology",
                        "industry":"Software",
                        "longBusinessSummary":"Synthetic business"
                      },
                      "recommendationTrend":{"trend":[{"period":"0m","strongBuy":3}]}
                    }]}}
                    """);
            }

            @Override
            public JsonNode news(String symbol, int count) {
                requestedNewsCount.set(count);
                return json("""
                    {"Content":{"result":[
                      {"title":"Synthetic headline","publisher":"Fixture News",
                       "providerPublishTime":1767225600}
                    ]}}
                    """);
            }
        };

        List<MarketDataPipelineRecord> records = source(gateway).fetchSource(
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
            "YAHOO_QUERY",
            List.of(instrument("XNSE", "NSE", "ALPHA")),
            null,
            null
        );

        assertThat(records).hasSize(1);
        assertThat(records.get(0).sourceOverride()).isEqualTo("YAHOO_QUERY");
        assertThat(records.get(0).payload().path("sector").asText()).isEqualTo("Technology");
        assertThat(records.get(0).payload().path("industry").asText()).isEqualTo("Software");
        assertThat(records.get(0).payload().path("analyst_count").asInt()).isEqualTo(8);
        assertThat(records.get(0).payload().path("target_mean_price").asDouble())
            .isEqualTo(125.25);
        assertThat(records.get(0).payload().path("recommendation_trend")
            .path("trend").get(0).path("strongBuy").asInt()).isEqualTo(3);
        assertThat(records.get(0).payload().path("recent_headlines").get(0)
            .path("title").asText()).isEqualTo("Synthetic headline");
        assertThat(requestedNewsCount.get()).isEqualTo(5);
    }

    @Test
    void rejectsMissingYahooFundamentalsWithoutFabricatingOrOverwritingData() {
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                return json("{\"quoteSummary\":{\"result\":null}}");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                return json("{}");
            }
        };

        assertThatThrownBy(() -> source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(instrument("XNSE", "NSE", "ALPHA")),
            null,
            null
        ))
            .isInstanceOf(MarketDataPartialFetchException.class)
            .satisfies(failure -> {
                MarketDataPartialFetchException partial =
                    (MarketDataPartialFetchException) failure;
                assertThat(partial.failedInstrumentKey())
                    .isEqualTo("XNSE|ISIN:INE0000000001");
                assertThat(partial.completedRecords()).isEmpty();
                assertThat(partial.getCause()).hasMessageContaining("no fundamentals");
            });
    }

    @Test
    void rejectsBlankTickerBeforeCallingYahooFundamentals() {
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                throw new AssertionError("Blank tickers must not call Yahoo.");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("Blank tickers must not call Yahoo.");
            }
        };
        MarketDataInstrument missingSymbol = new MarketDataInstrument(
            "XNSE|ISIN:INE0000000001",
            " ",
            "NSE",
            "XNSE",
            "{}",
            "{}"
        );

        assertThatThrownBy(() -> source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(missingSymbol),
            null,
            null
        ))
            .isInstanceOf(YahooMappingUnavailableException.class)
            .satisfies(failure -> assertThat(
                ((YahooMappingUnavailableException) failure).instrumentKeys()
            ).containsExactly("XNSE|ISIN:INE0000000001"));
    }

    @Test
    void rejectsIsinTickerAsUnavailableYahooMapping() {
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                throw new AssertionError("ISIN tickers must not call Yahoo.");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("ISIN tickers must not call Yahoo.");
            }
        };
        MarketDataInstrument isinInstrument = new MarketDataInstrument(
            "XNSE|LEGACY_GGHP:opaque",
            "INE015D01022",
            "NSE",
            "XNSE",
            "{}",
            "{\"legacy_gghp\":\"NSE_EQ|INE015D01022\"}"
        );

        assertThatThrownBy(() -> source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(isinInstrument),
            null,
            null
        ))
            .isInstanceOf(YahooMappingUnavailableException.class)
            .satisfies(failure -> {
                YahooMappingUnavailableException unavailable =
                    (YahooMappingUnavailableException) failure;
                assertThat(unavailable.instrumentKeys()).containsExactly("XNSE|LEGACY_GGHP:opaque");
                assertThat(unavailable).hasMessageContaining("MISSING_AUTHORITATIVE_TICKER");
            });
    }

    @Test
    void resolvesAuthoritativeTickerFromCatalogSourcePayload() throws Exception {
        AtomicReference<String> requestedSymbol = new AtomicReference<>();
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                requestedSymbol.set(symbol);
                return json("{\"quoteSummary\":{\"result\":[{\"financialData\":{\"currentPrice\":{\"raw\":1}}}]}}");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("Fundamentals do not request news.");
            }
        };
        MarketDataInstrument instrument = new MarketDataInstrument(
            "XNSE|LEGACY_GGHP:opaque",
            "INE015D01022",
            "NSE",
            "XNSE",
            "{\"symbol\":\"EXAMPLE\",\"trading_symbol\":\"EXAMPLE\"}",
            "{}"
        );

        List<MarketDataPipelineRecord> records = source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(instrument),
            null,
            null
        );

        assertThat(requestedSymbol.get()).isEqualTo("EXAMPLE.NS");
        assertThat(records).hasSize(1);
    }

    @Test
    void mapsBseAndOpaqueLegacyIdentifiersOnlyFromAuthoritativeMetadata() throws Exception {
        AtomicReference<String> requestedSymbol = new AtomicReference<>();
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                requestedSymbol.set(symbol);
                return json("{\"quoteSummary\":{\"result\":[{\"financialData\":{\"currentPrice\":{\"raw\":1}}}]}}");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("Fundamentals do not request news.");
            }
        };
        MarketDataInstrument instrument = new MarketDataInstrument(
            "XBOM|LEGACY_GGHP:opaque",
            "INE015D01022",
            "BSE",
            "XBOM",
            "{\"symbol\":\"EXAMPLE\",\"trading_symbol\":\"EXAMPLE\"}",
            "{}"
        );

        List<MarketDataPipelineRecord> records = source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            List.of(instrument),
            null,
            null
        );

        assertThat(requestedSymbol.get()).isEqualTo("EXAMPLE.BO");
        assertThat(records).hasSize(1);
    }

    @Test
    void continuesValidFundamentalsAndReportsUnavailableMappingsTogether() {
        YahooFinanceGateway gateway = new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                if ("MISSING.NS".equals(symbol)) {
                    throw new IllegalStateException("Yahoo Finance rejected a request (HTTP 404).");
                }
                return json("{\"quoteSummary\":{\"result\":[{\"financialData\":{\"currentPrice\":{\"raw\":1}}}]}}");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                throw new AssertionError("Fundamentals do not request news.");
            }
        };
        List<MarketDataInstrument> instruments = List.of(
            instrument("XNSE", "NSE", "VALID"),
            new MarketDataInstrument(
                "XNSE|MISSING",
                "MISSING",
                "NSE",
                "XNSE",
                "{}",
                "{}"
            )
        );

        assertThatThrownBy(() -> source(gateway).fetch(
            MarketDataPipelineDataset.EQUITY_FUNDAMENTALS,
            instruments,
            null,
            null
        ))
            .isInstanceOf(YahooMappingUnavailableException.class)
            .satisfies(failure -> {
                YahooMappingUnavailableException unavailable =
                    (YahooMappingUnavailableException) failure;
                assertThat(unavailable.instrumentKeys()).containsExactly("XNSE|MISSING");
                assertThat(unavailable.completedRecords()).hasSize(1);
            });
    }

    @Test
    void supportsYahooEnrichmentIndependentlyFromUpstoxCredentials() {
        UpstoxYahooMarketDataSource source = source(new YahooFinanceGateway() {
            @Override
            public JsonNode quoteSummary(String symbol, List<String> modules) {
                return json("{}");
            }

            @Override
            public JsonNode news(String symbol, int count) {
                return json("{}");
            }
        });

        assertThat(source.supports(
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
            "YAHOO_QUERY"
        )).isTrue();
        assertThat(source.supports(
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
            "UPSTOX_OPTIONS"
        )).isFalse();
    }

    @Test
    void mapsNearestExpiryOptionChainAndPythonMetricsFromLocalFixture() throws Exception {
        AtomicReference<String> chainQuery = new AtomicReference<>();
        LocalDate nearestExpiry = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(14);
        String chain = """
            {"data":[
              {"strike_price":100,"underlying_spot_price":102,
               "call_options":{"market_data":{"oi":10,"volume":20},
                 "option_greeks":{"iv":20,"delta":0.4,"gamma":0.1,"theta":-0.2,"vega":0.3}},
               "put_options":{"market_data":{"oi":20,"volume":30},
                 "option_greeks":{"iv":30,"delta":-0.6,"gamma":0.2,"theta":-0.3,"vega":0.4}}},
              {"strike_price":110,"underlying_spot_price":102,
               "call_options":{"market_data":{"oi":30,"volume":40},
                 "option_greeks":{"iv":22,"delta":0.5}},
               "put_options":{"market_data":{"oi":40,"volume":50},
                 "option_greeks":{"iv":32,"delta":-0.5}}}
            ]}
            """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/option/contract", exchange ->
            respond(exchange, 200, mapper.writeValueAsString(mapper.createObjectNode()
                .set("data", mapper.createArrayNode()
                    .add(mapper.createObjectNode().put(
                        "expiry", nearestExpiry.minusDays(20).toString()
                    ))
                    .add(mapper.createObjectNode().put(
                        "expiry", nearestExpiry.plusDays(14).toString()
                    ))
                    .add(mapper.createObjectNode().put(
                        "expiry", nearestExpiry.toString()
                    ))))));
        server.createContext("/v2/option/chain", exchange -> {
            chainQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, 200, chain);
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new YahooFinanceGateway() {
                    @Override
                    public JsonNode quoteSummary(String symbol, List<String> modules) {
                        throw new AssertionError("Option fixture must not call Yahoo.");
                    }

                    @Override
                    public JsonNode news(String symbol, int count) {
                        throw new AssertionError("Option fixture must not call Yahoo.");
                    }
                }
            );

            List<MarketDataPipelineRecord> records = source.fetchSource(
                MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
                "UPSTOX_OPTIONS",
                List.of(instrumentWithEligibility(
                    "XNSE", "NSE", "ALPHA", true, Instant.now()
                )),
                null,
                null
            );

            JsonNode options = records.get(0).payload();
            assertThat(records).hasSize(1);
            assertThat(options.path("status").asText()).isEqualTo("OK");
            assertThat(options.path("is_fno_eligible").asBoolean()).isTrue();
            assertThat(options.path("expiry").asText()).isEqualTo(nearestExpiry.toString());
            assertThat(chainQuery.get()).contains("expiry_date=" + nearestExpiry);
            assertThat(options.path("total_call_oi").asLong()).isEqualTo(40);
            assertThat(options.path("total_put_oi").asLong()).isEqualTo(60);
            assertThat(options.path("pcr_oi").asDouble()).isEqualTo(1.5);
            assertThat(options.path("max_pain_strike").asInt()).isEqualTo(110);
            assertThat(options.path("atm_greeks").path("atm_strike").asInt()).isEqualTo(100);
            assertThat(options.path("atm_greeks").path("atm_iv").asDouble()).isEqualTo(25.0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void catalogClassifiesCurrentNseFoUnderlyingsByIsinAndSymbol() throws Exception {
        String futureExpiry = LocalDate.now(ZoneId.of("Asia/Kolkata"))
            .plusDays(30)
            .toString();
        ArrayNode master = mapper.createArrayNode();
        master.add(equity("NSE_EQ", "NSE_EQ|INE0000000001", "ALPHA", "INE0000000001"));
        master.add(equity("BSE_EQ", "BSE_EQ|INE0000000001", "ALPHA", "INE0000000001"));
        master.add(equity("NSE_EQ", "NSE_EQ|INE0000000002", "BETA", "INE0000000002"));
        master.add(equity("BSE_EQ", "BSE_EQ|INE0000000002", "BETA", "INE0000000002"));
        master.add(equity("NSE_EQ", "NSE_EQ|INE0000000003", "GAMMA", "INE0000000003"));
        master.add(equity("NSE_EQ", "NSE_EQ|INE0000000004", "DELTA", "INE0000000004"));
        master.add(equity("NSE_EQ", "NSE_EQ|INE0000000001", "ALPHA", "INE0000000001"));
        master.add(fo("OPTSTK", "EQUITY", "underlying_isin",
            "INE0000000001", futureExpiry));
        ObjectNode futureByKey = fo(
            "FUTSTK", "EQUITY", "underlying_key",
            "NSE_EQ|INE0000000002", futureExpiry
        );
        futureByKey.put("expiry", 4_102_444_799_000L);
        master.add(futureByKey);
        master.add(fo("CE", "EQUITY", "underlying_isin",
            "INE0000000003", "2020-01-01"));
        master.add(fo("PE", "INDEX", "underlying_symbol", "GAMMA", futureExpiry));
        master.add(fo("FUT", "EQUITY", "underlying_symbol", "DELTA", futureExpiry));

        AtomicReference<byte[]> currentMaster = new AtomicReference<>(gzip(master.toString()));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/master", exchange ->
            respondBytes(exchange, 200, currentMaster.get()));
        server.createContext("/bse", exchange -> respond(exchange, 200, "[]"));
        server.start();
        try {
            String localBase = "http://127.0.0.1:" + server.getAddress().getPort();
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                localBase,
                "http://chart.test",
                "",
                new NoopYahooGateway(),
                localBase + "/master",
                localBase + "/bse"
            );

            List<MarketDataPipelineRecord> firstRefresh = source.fetch(
                MarketDataPipelineDataset.INSTRUMENT_CATALOG,
                List.of(),
                null,
                null
            );

            assertThat(firstRefresh).hasSize(6);
            assertThat(record(firstRefresh, "NSE_EQ|INE0000000001")
                .payload().path("is_fno").asBoolean()).isTrue();
            assertThat(record(firstRefresh, "BSE_EQ|INE0000000001")
                .payload().path("is_fno").asBoolean()).isTrue();
            assertThat(record(firstRefresh, "NSE_EQ|INE0000000002")
                .payload().path("is_fno").asBoolean()).isTrue();
            assertThat(record(firstRefresh, "BSE_EQ|INE0000000002")
                .payload().path("is_fno").asBoolean()).isFalse();
            assertThat(record(firstRefresh, "NSE_EQ|INE0000000003")
                .payload().path("is_fno").asBoolean()).isFalse();
            assertThat(record(firstRefresh, "NSE_EQ|INE0000000004")
                .payload().path("is_fno").asBoolean()).isTrue();
            assertThat(firstRefresh).allSatisfy(item ->
                assertThat(item.sourceVersion()).isEqualTo("UPSTOX_NSE_FO_MASTER_V1"));

            ArrayNode refreshedMaster = mapper.createArrayNode();
            refreshedMaster.add(equity(
                "NSE_EQ", "NSE_EQ|INE0000000001", "ALPHA", "INE0000000001"
            ));
            currentMaster.set(gzip(refreshedMaster.toString()));
            List<MarketDataPipelineRecord> nextRefresh = source.fetch(
                MarketDataPipelineDataset.INSTRUMENT_CATALOG,
                List.of(),
                null,
                null
            );

            assertThat(nextRefresh).hasSize(1);
            assertThat(nextRefresh.get(0).payload().path("is_fno").asBoolean()).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void confirmedNonFnoInstrumentSkipsOptionsProviderCall() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/option/contract", exchange -> {
            requests.incrementAndGet();
            respond(exchange, 200, "{\"data\":[]}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );

            List<MarketDataPipelineRecord> records = source.fetchSource(
                MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
                "UPSTOX_OPTIONS",
                List.of(instrumentWithEligibility(
                    "XNSE", "NSE", "NONFNO", false, Instant.now()
                )),
                null,
                null
            );

            assertThat(records).hasSize(1);
            assertThat(records.get(0).payload().path("status").asText()).isEqualTo("NOT_FNO");
            assertThat(records.get(0).payload().path("is_fno_eligible").asBoolean()).isFalse();
            assertThat(requests).hasValue(0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void unknownAndStaleEligibilityDoNotBecomeIneligibleOnProvider404()
        throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/option/contract", exchange -> {
            requests.incrementAndGet();
            respond(exchange, 404, "{}");
        });
        server.start();
        try {
            UpstoxYahooMarketDataSource source = new UpstoxYahooMarketDataSource(
                mapper,
                HttpClient.newHttpClient(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "http://chart.test",
                "fixture-token",
                new NoopYahooGateway()
            );
            MarketDataInstrument unknown = instrumentWithCatalogState(
                "XNSE", "NSE", "UNKNOWN", true, null
            );
            MarketDataInstrument stale = instrumentWithCatalogState(
                "XNSE", "NSE", "STALE", true, Instant.now().minus(Duration.ofHours(13))
            );

            for (MarketDataInstrument instrument : List.of(unknown, stale)) {
                assertThatThrownBy(() -> source.fetchSource(
                    MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
                    "UPSTOX_OPTIONS",
                    List.of(instrument),
                    null,
                    null
                ))
                    .isInstanceOf(MarketDataPartialFetchException.class)
                    .satisfies(failure -> {
                        MarketDataPartialFetchException partial =
                            (MarketDataPartialFetchException) failure;
                        assertThat(partial.getCause()).hasMessageContaining("HTTP 404");
                        assertThat(partial.completedRecords()).isEmpty();
                    });
            }

            assertThat(requests).hasValue(2);
            assertThat(unknown.sourcePayloadJson()).contains("\"is_fno\":true");
            assertThat(stale.sourcePayloadJson()).contains("\"is_fno\":true");
        } finally {
            server.stop(0);
        }
    }

    private ObjectNode equity(String segment, String key, String symbol, String isin) {
        return mapper.createObjectNode()
            .put("segment", segment)
            .put("instrument_type", "EQ")
            .put("instrument_key", key)
            .put("trading_symbol", symbol)
            .put("isin", isin);
    }

    private ObjectNode fo(
        String instrumentType,
        String underlyingType,
        String underlyingField,
        String underlying,
        String expiry
    ) {
        return mapper.createObjectNode()
            .put("segment", "NSE_FO")
            .put("instrument_type", instrumentType)
            .put("underlying_type", underlyingType)
            .put(underlyingField, underlying)
            .put("expiry", expiry);
    }

    private MarketDataPipelineRecord record(
        List<MarketDataPipelineRecord> records,
        String instrumentKey
    ) {
        return records.stream()
            .filter(item -> instrumentKey.equals(item.instrumentKey()))
            .findFirst()
            .orElseThrow();
    }

    private MarketDataInstrument instrumentWithEligibility(
        String mic,
        String exchange,
        String ticker,
        boolean eligible,
        Instant refreshedAt
    ) {
        return instrumentWithCatalogState(mic, exchange, ticker, eligible, refreshedAt);
    }

    private MarketDataInstrument instrumentWithCatalogState(
        String mic,
        String exchange,
        String ticker,
        boolean eligible,
        Instant refreshedAt
    ) {
        ObjectNode payload = mapper.createObjectNode()
            .put("is_fno", eligible)
            .put("is_fno_source", "UPSTOX_NSE_FO_MASTER_V1");
        return new MarketDataInstrument(
            mic + "|ISIN:INE0000000001",
            ticker,
            exchange,
            mic,
            payload.toString(),
            "{}",
            "SUCCEEDED",
            "UPSTOX_NSE_FO_MASTER_V1",
            refreshedAt
        );
    }

    private byte[] gzip(String content) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) {
            gzip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return output.toByteArray();
    }

    private void respond(
        com.sun.net.httpserver.HttpExchange exchange,
        int status,
        String body
    ) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private void respondBytes(
        com.sun.net.httpserver.HttpExchange exchange,
        int status,
        byte[] bytes
    ) throws IOException {
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private UpstoxYahooMarketDataSource source(YahooFinanceGateway gateway) {
        return new UpstoxYahooMarketDataSource(
            mapper,
            HttpClient.newHttpClient(),
            "https://upstox.test",
            "https://chart.test",
            "",
            gateway
        );
    }

    private static final class NoopYahooGateway implements YahooFinanceGateway {
        @Override
        public JsonNode quoteSummary(String symbol, List<String> modules) {
            throw new AssertionError("This fixture must not call Yahoo.");
        }

        @Override
        public JsonNode news(String symbol, int count) {
            throw new AssertionError("This fixture must not call Yahoo.");
        }
    }

    private MarketDataInstrument instrument(String mic, String exchange, String ticker) {
        return new MarketDataInstrument(
            mic + "|ISIN:INE0000000001",
            ticker,
            exchange,
            mic,
            "{}",
            "{\"upstox_instrument_key\":\"NSE_EQ|INE0000000001\"}"
        );
    }

    private JsonNode json(String value) {
        try {
            return mapper.readTree(value);
        } catch (java.io.IOException exception) {
            throw new AssertionError(exception);
        }
    }
}
