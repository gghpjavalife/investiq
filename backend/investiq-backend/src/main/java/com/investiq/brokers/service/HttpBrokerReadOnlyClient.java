package com.investiq.brokers.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.brokers.exception.BrokerIntegrationUnavailableException;
import com.investiq.brokers.model.BrokerAccountIdentity;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.brokers.model.BrokerSyncFeed;
import com.investiq.brokers.model.BrokerSyncFeedDiagnostic;
import com.investiq.brokers.model.BrokerSyncFeedStatus;
import com.investiq.security.VerifiedOwnerScope;
import java.net.URI;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
@ConditionalOnProperty(
    name = "investiq.brokers.read-only.enabled",
    havingValue = "true",
    matchIfMissing = true
)
public class HttpBrokerReadOnlyClient implements BrokerReadOnlyClient {
    private static final ObjectMapper ERROR_RESPONSE_MAPPER = new ObjectMapper();
    private static final ObjectMapper MUTUAL_FUND_RESPONSE_MAPPER = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Set<String> SAFE_DIAGNOSTIC_QUERY_PARAMETERS =
        Set.of("api_version", "segment");
    private static final Pattern SAFE_DIAGNOSTIC_VALUE =
        Pattern.compile("[A-Za-z0-9._-]{1,32}");
    private static final Pattern SAFE_PROVIDER_ERROR_CODE =
        Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final RestClient restClient;
    private final BrokerOAuthProperties properties;
    private final BrokerOAuthService oauth;
    private final Map<String, BrokerAccountIdentity> accountIdentities =
        new ConcurrentHashMap<>();

    @Autowired
    public HttpBrokerReadOnlyClient(
        RestClient.Builder builder,
        BrokerOAuthProperties properties,
        BrokerOAuthService oauth
    ) {
        this(buildRestClient(builder), properties, oauth);
    }

    private static RestClient buildRestClient(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(java.time.Duration.ofSeconds(5));
        requestFactory.setReadTimeout(java.time.Duration.ofSeconds(10));
        return builder.clone().requestFactory(requestFactory).build();
    }

    HttpBrokerReadOnlyClient(
        RestClient restClient,
        BrokerOAuthProperties properties,
        BrokerOAuthService oauth
    ) {
        this.restClient = restClient;
        this.properties = properties;
        this.oauth = oauth;
    }

    @Override
    public BrokerReadOnlySnapshot fetch(VerifiedOwnerScope owner, BrokerId broker) {
        char[] token = oauth.accessToken(owner, broker);
        try {
            String accessToken = new String(token);
            return switch (broker) {
                case UPSTOX -> fetchUpstox(owner, accessToken);
                case ZERODHA -> fetchZerodha(owner, accessToken);
                case DHAN -> fetchDhan(owner, accessToken);
                case ANGEL_ONE -> throw new BrokerIntegrationUnavailableException();
            };
        } finally {
            java.util.Arrays.fill(token, '\0');
        }
    }

    @Override
    public void clearAccountIdentity(VerifiedOwnerScope owner, BrokerId broker) {
        accountIdentities.remove(identityKey(owner, broker));
    }

    private BrokerReadOnlySnapshot fetchUpstox(VerifiedOwnerScope owner, String token) {
        String base = properties.getUpstox().getApiBaseUri();
        Map<String, String> headers = Map.of(
            "Authorization", "Bearer " + token,
            "Content-Type", MediaType.APPLICATION_JSON_VALUE
        );
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        Instant attemptedAt = Instant.now();
        Object account = feed(diagnostics, BrokerSyncFeed.CASH, "Upstox cash",
            () -> get(base + "/user/get-funds-and-margin?api_version=2.0&segment=SEC", headers));
        Object positions = feed(diagnostics, BrokerSyncFeed.TRADING, "Upstox positions",
            () -> get(base + "/portfolio/short-term-positions?api_version=2.0", headers));
        Object holdings = feed(diagnostics, BrokerSyncFeed.EQUITY, "Upstox holdings",
            () -> refreshUpstoxPrices(
                base,
                token,
                get(base + "/portfolio/long-term-holdings?api_version=2.0", headers)
            ));
        Object mutualFunds = feed(
            diagnostics,
            BrokerSyncFeed.MUTUAL_FUNDS,
            "Mutual-fund holdings",
            () -> getExactNumbers(base + "/mf/holdings", headers)
        );
        BrokerAccountIdentity identity = accountIdentity(
            owner,
            BrokerId.UPSTOX,
            diagnostics,
            () -> get(base + "/user/profile?api_version=2.0", headers),
            "Upstox"
        );
        return new BrokerReadOnlySnapshot(
            account, positions, holdings, mutualFunds, identity, Instant.now(), diagnostics
        );
    }

    private Object getExactNumbers(String uri, Map<String, String> headers) {
        String response = get(URI.create(uri), headers, String.class);
        if (response == null || response.isBlank()) {
            throw new BrokerDataException(
                "Upstox returned an empty mutual-fund holdings response."
            );
        }
        try {
            return MUTUAL_FUND_RESPONSE_MAPPER.readValue(response, Object.class);
        } catch (JsonProcessingException exception) {
            throw new BrokerDataException(
                "Upstox returned a malformed mutual-fund holdings response."
            );
        }
    }

    private Object refreshUpstoxPrices(String base, String token, Object payload) {
        List<?> source = rows(payload);
        List<Map<String, Object>> holdings = copyRows(source);
        List<String> instrumentKeys = holdings.stream()
            .map(row -> value(row, "instrument_token"))
            .filter(value -> !value.isBlank())
            .map(this::normalizeUpstoxInstrumentKey)
            .toList();
        if (instrumentKeys.isEmpty()) {
            return payload;
        }
        URI uri = UriComponentsBuilder.fromUriString(base)
            .replacePath("/v3/market-quote/ltp")
            .replaceQuery(null)
            .queryParam("instrument_key", String.join(",", instrumentKeys))
            .build()
            .encode()
            .toUri();
        Object quotePayload = get(uri, Map.of(
            "Authorization", "Bearer " + token,
            "Content-Type", MediaType.APPLICATION_JSON_VALUE
        ));
        Map<?, ?> quotes = object(object(quotePayload).get("data"));
        for (Map<String, Object> holding : holdings) {
            String key = normalizeUpstoxInstrumentKey(value(holding, "instrument_token"));
            Map<?, ?> quote = object(quotes.get(key));
            if (quote.isEmpty()) {
                for (Object candidate : quotes.values()) {
                    Map<?, ?> candidateQuote = object(candidate);
                    Object instrumentToken = candidateQuote.get("instrument_token");
                    if (instrumentToken != null
                        && key.equals(normalizeUpstoxInstrumentKey(instrumentToken.toString()))) {
                        quote = candidateQuote;
                        break;
                    }
                }
            }
            Object price = quote.get("last_price");
            if (price != null) {
                holding.put("last_price", price);
            }
        }
        return Map.of("data", holdings);
    }

    private String normalizeUpstoxInstrumentKey(String key) {
        return key.trim().toUpperCase(Locale.ROOT).replace(':', '|');
    }

    private BrokerReadOnlySnapshot fetchZerodha(VerifiedOwnerScope owner, String token) {
        var config = properties.getZerodha();
        Map<String, String> headers = Map.of(
            "Authorization", "token " + config.getClientId() + ":" + token,
            "X-Kite-Version", "3"
        );
        String base = config.getApiBaseUri();
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        Object account = feed(diagnostics, BrokerSyncFeed.CASH, "Zerodha cash",
            () -> get(base + "/user/margins/equity", headers));
        Object positions = feed(diagnostics, BrokerSyncFeed.TRADING, "Zerodha positions",
            () -> get(base + "/portfolio/positions", headers));
        Object holdings = feed(diagnostics, BrokerSyncFeed.EQUITY, "Zerodha holdings",
            () -> get(base + "/portfolio/holdings", headers));
        unsupported(diagnostics, BrokerSyncFeed.MUTUAL_FUNDS,
            "The InvestIQ Zerodha adapter does not normalize mutual-fund holdings yet.");
        BrokerAccountIdentity identity = accountIdentity(
            owner,
            BrokerId.ZERODHA,
            diagnostics,
            () -> get(base + "/user/profile", headers),
            "Zerodha"
        );
        return new BrokerReadOnlySnapshot(
            account,
            positions,
            holdings,
            null,
            identity,
            Instant.now(),
            diagnostics
        );
    }

    private BrokerReadOnlySnapshot fetchDhan(VerifiedOwnerScope owner, String token) {
        var config = properties.getDhan();
        Map<String, String> headers = Map.of(
            "access-token", token,
            "client-id", config.getClientId()
        );
        String base = config.getApiBaseUri();
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        Object account = feed(diagnostics, BrokerSyncFeed.CASH, "Dhan cash",
            () -> get(base + "/fundlimit", headers));
        List<Map<String, Object>> positionRows = feed(
            diagnostics,
            BrokerSyncFeed.TRADING,
            "Dhan positions",
            () -> copyRows(rows(get(base + "/positions", headers)))
        );
        List<Map<String, Object>> holdingRows = feed(
            diagnostics,
            BrokerSyncFeed.EQUITY,
            "Dhan holdings",
            () -> copyRows(rows(get(base + "/holdings", headers)))
        );
        boolean positionsAvailable = positionRows != null;
        boolean holdingsAvailable = holdingRows != null;
        List<Map<String, Object>> positions = positionsAvailable
            ? positionRows
            : new ArrayList<>();
        List<Map<String, Object>> holdings = holdingsAvailable
            ? holdingRows
            : new ArrayList<>();
        List<Integer> securityIds = new ArrayList<>();
        for (Map<String, Object> row : positions) {
            addSecurityId(row, securityIds);
        }
        for (Map<String, Object> row : holdings) {
            addSecurityId(row, securityIds);
        }
        if (!securityIds.isEmpty()) {
            Instant quoteAttemptedAt = Instant.now();
            try {
                Object quotePayload = post(
                    base + "/marketfeed/ltp",
                    headers,
                    Map.of("NSE_EQ", securityIds)
                );
                enrichDhanPrices(quotePayload, positions);
                enrichDhanPrices(quotePayload, holdings);
            } catch (BrokerDataException exception) {
                markFeedError(
                    diagnostics,
                    BrokerSyncFeed.TRADING,
                    "Dhan position quote enrichment",
                    quoteAttemptedAt,
                    exception
                );
                markFeedError(
                    diagnostics,
                    BrokerSyncFeed.EQUITY,
                    "Dhan holding quote enrichment",
                    quoteAttemptedAt,
                    exception
                );
                positionsAvailable = false;
                holdingsAvailable = false;
            }
        }
        unsupported(diagnostics, BrokerSyncFeed.MUTUAL_FUNDS,
            "Dhan does not expose a mutual-fund holdings endpoint.");
        BrokerAccountIdentity identity = accountIdentity(
            owner,
            BrokerId.DHAN,
            diagnostics,
            () -> get(base + "/profile", headers),
            "Dhan"
        );
        return new BrokerReadOnlySnapshot(
            account,
            positionsAvailable ? Map.of("data", positions) : null,
            holdingsAvailable ? Map.of("data", holdings) : null,
            null,
            identity,
            Instant.now(),
            diagnostics
        );
    }

    private <T> T feed(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed,
        String label,
        Supplier<T> request
    ) {
        Instant startedAt = Instant.now();
        try {
            T value = request.get();
            Instant completedAt = Instant.now();
            diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
                BrokerSyncFeedStatus.SUCCESS,
                label + " refreshed.",
                startedAt,
                completedAt,
                null,
                null,
                completedAt
            ));
            return value;
        } catch (BrokerDataException exception) {
            markFeedError(diagnostics, feed, label, startedAt, exception);
            return null;
        }
    }

    private void markFeedError(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed,
        String label,
        Instant attemptedAt,
        BrokerDataException exception
    ) {
        Instant completedAt = Instant.now();
        Instant retryAt = exception.retryAfterSeconds() == null
            ? null
            : completedAt.plusSeconds(exception.retryAfterSeconds());
        diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
            BrokerSyncFeedStatus.ERROR,
            label + " failed: " + exception.getMessage(),
            attemptedAt,
            completedAt,
            exception.httpStatus(),
            retryAt,
            null
        ));
    }

    private void unsupported(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed,
        String message
    ) {
        Instant now = Instant.now();
        diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
            BrokerSyncFeedStatus.UNSUPPORTED,
            message,
            now,
            now,
            null,
            null,
            null
        ));
    }

    private BrokerAccountIdentity accountIdentity(
        VerifiedOwnerScope owner,
        BrokerId broker,
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        Supplier<Object> request,
        String provider
    ) {
        String key = identityKey(owner, broker);
        BrokerAccountIdentity cached = accountIdentities.get(key);
        if (cached != null) {
            Instant now = Instant.now();
            diagnostics.put(BrokerSyncFeed.ACCOUNT_PROFILE, new BrokerSyncFeedDiagnostic(
                BrokerSyncFeedStatus.SUCCESS,
                "Verified " + provider + " account identity is available.",
                now,
                now,
                null,
                null,
                now
            ));
            return cached;
        }

        Object payload = feed(
            diagnostics,
            BrokerSyncFeed.ACCOUNT_PROFILE,
            provider + " account profile",
            request
        );
        if (payload == null) {
            return null;
        }
        Map<?, ?> root = object(payload);
        Object nestedData = root.get("data");
        Map<?, ?> data = nestedData instanceof Map<?, ?> map ? map : root;
        if (payload instanceof List<?> rootList && !rootList.isEmpty()) {
            data = object(rootList.getFirst());
        } else if (nestedData instanceof List<?> list && !list.isEmpty()) {
            data = object(list.getFirst());
        }
        String displayName = firstText(data, switch (broker) {
            case UPSTOX -> new String[] {"user_name", "user_shortname"};
            case ZERODHA -> new String[] {"user_name", "user_shortname"};
            case DHAN -> new String[] {"dhanClientName", "name"};
            default -> new String[] {};
        });
        String identifier = firstText(data, switch (broker) {
            case UPSTOX, ZERODHA -> new String[] {"user_id"};
            case DHAN -> new String[] {"dhanClientId", "clientId"};
            default -> new String[] {};
        });
        if (displayName.isBlank() && identifier.isBlank()) {
            return null;
        }
        BrokerAccountIdentity identity = new BrokerAccountIdentity(
            displayName.isBlank() ? null : displayName,
            identifier.isBlank() ? null : identifier
        );
        accountIdentities.put(key, identity);
        return identity;
    }

    private String identityKey(VerifiedOwnerScope owner, BrokerId broker) {
        return owner.value() + ":" + broker.name();
    }

    private String firstText(Map<?, ?> data, String[] keys) {
        for (String key : keys) {
            Object value = data.get(key);
            if (value != null && !value.toString().isBlank()) {
                return value.toString().trim();
            }
        }
        return "";
    }

    private void addSecurityId(Map<String, Object> row, List<Integer> ids) {
        if (!"NSE_EQ".equalsIgnoreCase(value(row, "exchangeSegment"))) {
            return;
        }
        String rawId = value(row, "securityId");
        if (!rawId.matches("\\d+")) {
            return;
        }
        int id;
        try {
            id = Integer.parseInt(rawId);
        } catch (NumberFormatException exception) {
            throw new BrokerDataException("Dhan returned an invalid equity security identifier.");
        }
        if (!ids.contains(id)) {
            ids.add(id);
        }
    }

    private void enrichDhanPrices(Object payload, List<Map<String, Object>> rows) {
        Map<?, ?> data = object(object(payload).get("data"));
        Map<?, ?> quotes = object(data.get("NSE_EQ"));
        for (Map<String, Object> row : rows) {
            Object quoteValue = quotes.get(value(row, "securityId"));
            Map<?, ?> quote = object(quoteValue);
            Object price = quote.get("last_price");
            if (price == null) {
                price = quote.get("lastPrice");
            }
            if (price != null) {
                row.put("last_price", price);
            }
        }
    }

    private Object get(String uri, Map<String, String> headers) {
        return get(URI.create(uri), headers);
    }

    private Object get(URI uri, Map<String, String> headers) {
        return get(uri, headers, Object.class);
    }

    private <T> T get(URI uri, Map<String, String> headers, Class<T> responseType) {
        try {
            return restClient.get()
                .uri(uri)
                .headers(target -> headers.forEach(target::set))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(responseType);
        } catch (RestClientResponseException exception) {
            Long retryAfterSeconds = retryAfterSeconds(exception.getResponseHeaders());
            throw new BrokerDataException(
                requestFailureMessage(uri.toString(), exception),
                exception.getStatusCode().value(),
                retryAfterSeconds
            );
        } catch (RestClientException exception) {
            throw new BrokerDataException("Broker read-only request failed due to a network or timeout error.");
        }
    }

    private Object post(String uri, Map<String, String> headers, Object body) {
        try {
            return restClient.post()
                .uri(uri)
                .headers(target -> headers.forEach(target::set))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Object.class);
        } catch (RestClientResponseException exception) {
            Long retryAfterSeconds = retryAfterSeconds(exception.getResponseHeaders());
            throw new BrokerDataException(
                requestFailureMessage(uri, exception),
                exception.getStatusCode().value(),
                retryAfterSeconds
            );
        } catch (RestClientException exception) {
            throw new BrokerDataException("Broker read-only quote request failed due to a network or timeout error.");
        }
    }

    private String requestFailureMessage(
        String uri,
        RestClientResponseException exception
    ) {
        String message = "Broker read-only request to " + safeRequestTarget(uri)
            + " failed with HTTP " + exception.getStatusCode().value();
        String providerCode = providerErrorCode(exception.getResponseBodyAsString());
        if (providerCode != null) {
            message += " (provider code: " + providerCode + ")";
        }
        return message + ".";
    }

    private String safeRequestTarget(String requestUri) {
        URI uri = URI.create(requestUri);
        List<String> safeParameters = new ArrayList<>();
        String query = uri.getRawQuery();
        if (query != null) {
            for (String parameter : query.split("&")) {
                int separator = parameter.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                String name = parameter.substring(0, separator);
                String value = parameter.substring(separator + 1);
                if (SAFE_DIAGNOSTIC_QUERY_PARAMETERS.contains(name)
                    && SAFE_DIAGNOSTIC_VALUE.matcher(value).matches()) {
                    safeParameters.add(name + "=" + value);
                }
            }
        }
        String path = uri.getRawPath();
        return safeParameters.isEmpty()
            ? path
            : path + "?" + String.join("&", safeParameters);
    }

    private String providerErrorCode(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode root = ERROR_RESPONSE_MAPPER.readTree(responseBody);
            JsonNode code = root == null ? null : root.findValue("errorCode");
            if (code == null && root != null) {
                code = root.findValue("error_code");
            }
            if (code == null || !code.isTextual()) {
                return null;
            }
            String value = code.asText();
            return SAFE_PROVIDER_ERROR_CODE.matcher(value).matches() ? value : null;
        } catch (JsonProcessingException exception) {
            return null;
        }
    }

    private List<?> rows(Object payload) {
        Object value = payload;
        if (value instanceof Map<?, ?> map && map.containsKey("data")) {
            value = map.get("data");
        }
        if (value instanceof List<?> list) {
            return list;
        }
        throw new BrokerDataException("Broker returned an invalid read-only list response.");
    }

    private List<Map<String, Object>> copyRows(List<?> rows) {
        List<Map<String, Object>> copied = new ArrayList<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)) {
                throw new BrokerDataException("Broker returned an invalid read-only row.");
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            row.forEach((key, item) -> copy.put(String.valueOf(key), item));
            copied.add(copy);
        }
        return copied;
    }

    private Map<?, ?> object(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private Long retryAfterSeconds(HttpHeaders headers) {
        if (headers == null || headers.getFirst(HttpHeaders.RETRY_AFTER) == null) {
            return null;
        }
        try {
            long seconds = Long.parseLong(headers.getFirst(HttpHeaders.RETRY_AFTER));
            return seconds > 0 && seconds <= Duration.ofHours(24).toSeconds()
                ? seconds
                : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private String value(Map<String, Object> row, String name) {
        Object value = row.get(name);
        return value == null ? "" : value.toString().trim();
    }
}
