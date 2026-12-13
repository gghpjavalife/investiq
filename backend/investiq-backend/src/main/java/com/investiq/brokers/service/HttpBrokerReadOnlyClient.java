package com.investiq.brokers.service;

import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.brokers.exception.BrokerIntegrationUnavailableException;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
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
    private final RestClient restClient;
    private final BrokerOAuthProperties properties;
    private final BrokerOAuthService oauth;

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
                case UPSTOX -> fetchUpstox(accessToken);
                case ZERODHA -> fetchZerodha(accessToken);
                case DHAN -> fetchDhan(accessToken);
                case ANGEL_ONE, CUSTOM -> throw new BrokerIntegrationUnavailableException();
            };
        } finally {
            java.util.Arrays.fill(token, '\0');
        }
    }

    private BrokerReadOnlySnapshot fetchUpstox(String token) {
        String base = properties.getUpstox().getApiBaseUri();
        Map<String, String> headers = Map.of("Authorization", "Bearer " + token);
        Object account = get(base + "/user/get-funds-and-margin?api_version=2.0&segment=SEC", headers);
        Object positions = get(base + "/portfolio/short-term-positions?api_version=2.0", headers);
        Object holdings = get(base + "/portfolio/long-term-holdings?api_version=2.0", headers);
        return new BrokerReadOnlySnapshot(account, positions, refreshUpstoxPrices(base, token, holdings), Instant.now());
    }

    private Object refreshUpstoxPrices(String base, String token, Object payload) {
        List<?> source = rows(payload);
        List<Map<String, Object>> holdings = copyRows(source);
        List<String> instrumentKeys = holdings.stream()
            .map(row -> value(row, "instrument_token"))
            .filter(value -> !value.isBlank())
            .toList();
        if (instrumentKeys.isEmpty()) {
            return payload;
        }
        String uri = UriComponentsBuilder.fromUriString(base + "/market-quote/ltp")
            .queryParam("instrument_key", String.join(",", instrumentKeys))
            .build()
            .encode()
            .toUriString();
        Object quotePayload = get(uri, Map.of("Authorization", "Bearer " + token));
        Map<?, ?> quotes = object(object(quotePayload).get("data"));
        for (Map<String, Object> holding : holdings) {
            String key = value(holding, "instrument_token");
            Map<?, ?> quote = object(quotes.get(key));
            Object price = quote.get("last_price");
            if (price != null) {
                holding.put("last_price", price);
            }
        }
        return Map.of("data", holdings);
    }

    private BrokerReadOnlySnapshot fetchZerodha(String token) {
        var config = properties.getZerodha();
        Map<String, String> headers = Map.of(
            "Authorization", "token " + config.getClientId() + ":" + token,
            "X-Kite-Version", "3"
        );
        String base = config.getApiBaseUri();
        Object account = get(base + "/user/margins/equity", headers);
        Object positions = get(base + "/portfolio/positions", headers);
        Object holdings = get(base + "/portfolio/holdings", headers);
        return new BrokerReadOnlySnapshot(account, positions, holdings, Instant.now());
    }

    private BrokerReadOnlySnapshot fetchDhan(String token) {
        var config = properties.getDhan();
        Map<String, String> headers = Map.of(
            "access-token", token,
            "client-id", config.getClientId()
        );
        String base = config.getApiBaseUri();
        Object account = get(base + "/fundlimit", headers);
        List<Map<String, Object>> positions = copyRows(rows(get(base + "/positions", headers)));
        List<Map<String, Object>> holdings = copyRows(rows(get(base + "/holdings", headers)));
        List<Integer> securityIds = new ArrayList<>();
        for (Map<String, Object> row : positions) {
            addSecurityId(row, securityIds);
        }
        for (Map<String, Object> row : holdings) {
            addSecurityId(row, securityIds);
        }
        if (!securityIds.isEmpty()) {
            Object quotePayload = post(
                base + "/marketfeed/ltp",
                headers,
                Map.of("NSE_EQ", securityIds)
            );
            enrichDhanPrices(quotePayload, positions);
            enrichDhanPrices(quotePayload, holdings);
        }
        return new BrokerReadOnlySnapshot(
            account,
            Map.of("data", positions),
            Map.of("data", holdings),
            Instant.now()
        );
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
        try {
            return restClient.get()
                .uri(uri)
                .headers(target -> headers.forEach(target::set))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(Object.class);
        } catch (RestClientResponseException exception) {
            throw new BrokerDataException(
                "Broker read-only request failed with HTTP " + exception.getStatusCode().value() + "."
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
            throw new BrokerDataException(
                "Broker read-only quote request failed with HTTP "
                    + exception.getStatusCode().value() + "."
            );
        } catch (RestClientException exception) {
            throw new BrokerDataException("Broker read-only quote request failed due to a network or timeout error.");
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

    private String value(Map<String, Object> row, String name) {
        Object value = row.get(name);
        return value == null ? "" : value.toString().trim();
    }
}
