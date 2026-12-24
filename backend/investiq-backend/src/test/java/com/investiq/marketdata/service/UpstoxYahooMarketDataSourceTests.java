package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class UpstoxYahooMarketDataSourceTests {
    private final ObjectMapper mapper = new ObjectMapper();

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
                List.of(instrument("XNSE", "NSE", "ALPHA")),
                null,
                null
            );

            JsonNode options = records.get(0).payload();
            assertThat(records).hasSize(1);
            assertThat(options.path("status").asText()).isEqualTo("OK");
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

    private MarketDataInstrument instrument(String mic, String exchange, String ticker) {
        return new MarketDataInstrument(
            mic + "|ISIN:INE0000000001",
            ticker,
            exchange,
            mic,
            "{}",
            "{}"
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
