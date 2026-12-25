package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class YahooFinanceHttpClient implements YahooFinanceGateway {
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Duration CRUMB_TTL = Duration.ofHours(1);

    private final HttpClient client;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String financeHomeUrl;
    private final String queryBaseUrl;
    private final String crumbBaseUrl;
    private volatile String crumb;
    private volatile Instant crumbFetchedAt;

    @Autowired
    public YahooFinanceHttpClient(
        ObjectMapper objectMapper,
        Clock clock,
        @Value("${investiq.market-data.yahoo-finance-home-url:https://finance.yahoo.com}")
        String financeHomeUrl,
        @Value("${investiq.market-data.yahoo-query-base-url:https://query2.finance.yahoo.com}")
        String queryBaseUrl,
        @Value("${investiq.market-data.yahoo-crumb-base-url:https://query2.finance.yahoo.com}")
        String crumbBaseUrl
    ) {
        this(
            objectMapper,
            clock,
            financeHomeUrl,
            queryBaseUrl,
            crumbBaseUrl,
            HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build()
        );
    }

    YahooFinanceHttpClient(
        ObjectMapper objectMapper,
        Clock clock,
        String financeHomeUrl,
        String queryBaseUrl,
        String crumbBaseUrl,
        HttpClient client
    ) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.financeHomeUrl = trimSlash(financeHomeUrl);
        this.queryBaseUrl = trimSlash(queryBaseUrl);
        this.crumbBaseUrl = trimSlash(crumbBaseUrl);
        this.client = client;
    }

    @Override
    public JsonNode quoteSummary(String symbol, List<String> modules) {
        if (symbol == null || symbol.isBlank() || modules == null || modules.isEmpty()) {
            throw new IllegalArgumentException("A Yahoo symbol and quote-summary modules are required.");
        }
        String requestedModules = String.join(",", modules);
        String url = queryBaseUrl + "/v10/finance/quoteSummary/" + encode(symbol)
            + "?modules=" + encode(requestedModules)
            + "&formatted=false&lang=en-US&region=US&corsDomain=finance.yahoo.com"
            + "&crumb=" + encode(requireCrumb());
        return getJson(url);
    }

    @Override
    public JsonNode news(String symbol, int count) {
        if (symbol == null || symbol.isBlank() || count < 1 || count > 25) {
            throw new IllegalArgumentException("A Yahoo symbol and bounded news count are required.");
        }
        String url = queryBaseUrl + "/v2/finance/news?symbols=" + encode(symbol)
            + "&count=" + count
            + "&lang=en-US&region=US&corsDomain=finance.yahoo.com"
            + "&crumb=" + encode(requireCrumb());
        return getJson(url);
    }

    private String requireCrumb() {
        Instant now = clock.instant();
        String current = crumb;
        Instant fetchedAt = crumbFetchedAt;
        if (current != null && fetchedAt != null
            && !now.isBefore(fetchedAt)
            && Duration.between(fetchedAt, now).compareTo(CRUMB_TTL) < 0) {
            return current;
        }
        synchronized (this) {
            now = clock.instant();
            current = crumb;
            fetchedAt = crumbFetchedAt;
            if (current != null && fetchedAt != null
                && !now.isBefore(fetchedAt)
                && Duration.between(fetchedAt, now).compareTo(CRUMB_TTL) < 0) {
                return current;
            }
            IllegalStateException lastFailure = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    getText(financeHomeUrl);
                    String value = getText(crumbBaseUrl + "/v1/test/getcrumb").trim();
                    if (value.isEmpty() || value.contains("<")) {
                        throw new IllegalStateException(
                            "Yahoo Finance did not provide a valid session crumb."
                        );
                    }
                    crumb = value;
                    crumbFetchedAt = now;
                    return value;
                } catch (IllegalStateException failure) {
                    lastFailure = failure;
                    crumb = null;
                    crumbFetchedAt = null;
                }
            }
            throw lastFailure == null
                ? new IllegalStateException("Yahoo Finance crumb session refresh failed.")
                : lastFailure;
        }
    }

    private String getText(String url) {
        RuntimeException lastFailure = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", financeHomeUrl)
                .GET()
                .build();
            try {
                HttpResponse<String> response = client.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
                );
                int status = response.statusCode();
                if (status == 429 || status >= 500) {
                    Duration delay = retryDelay(response, attempt);
                    lastFailure = new RetryableMarketDataException(
                        "Yahoo Finance temporarily rejected a request (HTTP "
                            + status + ").",
                        null,
                        delay
                    );
                    if (attempt < 2) {
                        pause(delay);
                    }
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new IllegalStateException(
                        "Yahoo Finance rejected a request (HTTP " + status + ")."
                    );
                }
                return response.body();
            } catch (IOException exception) {
                Duration delay = Duration.ofMillis(500L << attempt);
                lastFailure = new RetryableMarketDataException(
                    "Yahoo Finance request could not be completed.",
                    exception,
                    delay
                );
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Yahoo Finance request was interrupted.", exception);
            }
            if (attempt < 2) {
                pause(Duration.ofMillis(500L << attempt));
            }
        }
        throw lastFailure == null
            ? new IllegalStateException("Yahoo Finance retry loop ended unexpectedly.")
            : lastFailure;
    }

    private JsonNode getJson(String url) {
        String response = getText(url);
        try {
            return objectMapper.reader()
                .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(response);
        } catch (IOException exception) {
            throw new IllegalStateException("Yahoo Finance returned malformed JSON.", exception);
        }
    }

    private Duration retryDelay(HttpResponse<?> response, int attempt) {
        Duration retryAfter = HttpRetryAfter.parse(
            response.headers().firstValue("Retry-After").orElse(null),
            clock.instant()
        );
        long millis = retryAfter == null
            ? response.statusCode() == 429 ? 60_000 : 1_000L << attempt
            : retryAfter.toMillis();
        return Duration.ofMillis(Math.max(1_000, Math.min(millis, 60_000)));
    }

    private void pause(Duration delay) {
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Yahoo Finance retry was interrupted.", exception);
        }
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String trimSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }
}
