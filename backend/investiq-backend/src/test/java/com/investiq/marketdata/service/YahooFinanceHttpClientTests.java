package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.http.HttpClient;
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

    @Test
    void treatsYahooCrumbAuthenticationFailureAsAProviderSessionFailure() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger summaryRequests = new AtomicInteger();
        server.createContext("/", exchange -> respond(exchange, 200, "synthetic-home"));
        server.createContext("/v1/test/getcrumb", exchange -> respond(exchange, 401, "Unauthorized"));
        server.createContext("/v10/finance/quoteSummary/ALPHA.NS", exchange -> {
            summaryRequests.incrementAndGet();
            respond(exchange, 200, "{\"quoteSummary\":{\"result\":[{}]}}");
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            YahooFinanceHttpClient client = new YahooFinanceHttpClient(
                new ObjectMapper(),
                Clock.systemUTC(),
                baseUrl,
                baseUrl,
                baseUrl
            );

            assertThatThrownBy(() -> client.quoteSummary("ALPHA.NS", List.of("financialData")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 401");
            assertThat(summaryRequests).hasValue(0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void acquiresRootCookiesBeforeCrumbRequest() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger crumbCookies = new AtomicInteger();
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "A=test-cookie; Path=/");
            respond(exchange, 200, "synthetic-home");
        });
        server.createContext("/v1/test/getcrumb", exchange -> {
            if (exchange.getRequestHeaders().containsKey("Cookie")
                && exchange.getRequestHeaders().getFirst("Cookie").contains("A=test-cookie")) {
                crumbCookies.incrementAndGet();
            }
            respond(exchange, 200, "synthetic-crumb");
        });
        server.createContext("/v10/finance/quoteSummary/ALPHA.NS",
            exchange -> respond(exchange, 200,
                "{\"quoteSummary\":{\"result\":[{\"financialData\":{}}]}}"));
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            YahooFinanceHttpClient client = new YahooFinanceHttpClient(
                new ObjectMapper(), Clock.systemUTC(), baseUrl, baseUrl, baseUrl
            );

            client.quoteSummary("ALPHA.NS", List.of("financialData"));
            assertThat(crumbCookies).hasValue(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refreshesSessionAndRetriesCrumbAfterUnauthorizedResponse() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger crumbRequests = new AtomicInteger();
        server.createContext("/", exchange -> respond(exchange, 200, "synthetic-home"));
        server.createContext("/v1/test/getcrumb", exchange -> {
            if (crumbRequests.incrementAndGet() == 1) {
                respond(exchange, 401, "Unauthorized");
            } else {
                respond(exchange, 200, "refreshed-crumb");
            }
        });
        server.createContext("/v10/finance/quoteSummary/ALPHA.NS",
            exchange -> respond(exchange, 200,
                "{\"quoteSummary\":{\"result\":[{\"financialData\":{}}]}}"));
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            YahooFinanceHttpClient client = new YahooFinanceHttpClient(
                new ObjectMapper(), Clock.systemUTC(), baseUrl, baseUrl, baseUrl
            );

            client.quoteSummary("ALPHA.NS", List.of("financialData"));
            assertThat(crumbRequests).hasValue(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void followsSessionInitializationRedirectBeforeCrumbAcquisition() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger crumbRequests = new AtomicInteger();
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().add("Location", "/session/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/session/", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "A=redirect-cookie; Path=/");
            respond(exchange, 200, "synthetic-home");
        });
        server.createContext("/v1/test/getcrumb", exchange -> {
            crumbRequests.incrementAndGet();
            assertThat(exchange.getRequestHeaders().getFirst("Cookie"))
                .contains("A=redirect-cookie");
            respond(exchange, 200, "synthetic-crumb");
        });
        server.createContext("/v10/finance/quoteSummary/ALPHA.NS",
            exchange -> respond(exchange, 200,
                "{\"quoteSummary\":{\"result\":[{\"financialData\":{}}]}}"));
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient transport = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();
            YahooFinanceHttpClient client = new YahooFinanceHttpClient(
                new ObjectMapper(), Clock.systemUTC(), baseUrl, baseUrl, baseUrl, transport
            );

            client.quoteSummary("ALPHA.NS", List.of("financialData"));
            assertThat(crumbRequests).hasValue(1);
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
