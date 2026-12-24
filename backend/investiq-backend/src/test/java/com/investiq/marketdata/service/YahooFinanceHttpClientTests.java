package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class YahooFinanceHttpClientTests {
    @Test
    void preservesProviderDecimalPrecisionInQuoteSummaryPayloads() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger summaryRequests = new AtomicInteger();
        server.createContext("/", exchange -> respond(exchange, 200, "synthetic-home"));
        server.createContext(
            "/v1/test/getcrumb",
            exchange -> respond(exchange, 200, "synthetic-crumb")
        );
        server.createContext("/v10/finance/quoteSummary/ALPHA.NS", exchange -> {
            summaryRequests.incrementAndGet();
            respond(
                exchange,
                200,
                "{\"quoteSummary\":{\"result\":[{\"financialData\":{"
                    + "\"targetMeanPrice\":{\"raw\":123.123456789012345678}}}]}}"
            );
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            YahooFinanceHttpClient client = new YahooFinanceHttpClient(
                new ObjectMapper(),
                Clock.systemUTC(),
                baseUrl,
                baseUrl
            );

            var response = client.quoteSummary("ALPHA.NS", List.of("financialData"));

            assertThat(response.path("quoteSummary").path("result").get(0)
                .path("financialData").path("targetMeanPrice").path("raw")
                .decimalValue().toPlainString()).isEqualTo("123.123456789012345678");
            assertThat(summaryRequests).hasValue(1);
        } finally {
            server.stop(0);
        }
    }

    private void respond(
        com.sun.net.httpserver.HttpExchange exchange,
        int status,
        String response
    ) throws IOException {
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
