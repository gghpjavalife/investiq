package com.investiq.brokers.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.brokers.model.BrokerId;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class BrokerOAuthProviderClient {
    private static final ZoneId INDIA_ZONE = ZoneId.of("Asia/Kolkata");
    private final RestClient restClient;
    private final BrokerOAuthProperties properties;
    private final Clock clock;

    @Autowired
    public BrokerOAuthProviderClient(
        RestClient.Builder builder,
        BrokerOAuthProperties properties
    ) {
        this(buildRestClient(builder), properties, Clock.systemUTC());
    }

    private static RestClient buildRestClient(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(5));
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        return builder.clone().requestFactory(requestFactory).build();
    }

    BrokerOAuthProviderClient(
        RestClient restClient,
        BrokerOAuthProperties properties,
        Clock clock
    ) {
        this.restClient = restClient;
        this.properties = properties;
        this.clock = clock;
    }

    boolean isConfigured(BrokerId broker) {
        return switch (broker) {
            case UPSTOX -> properties.getUpstox().isConfigured();
            case ZERODHA -> properties.getZerodha().isConfigured();
            case DHAN -> properties.getDhan().isConfigured();
            case ANGEL_ONE, CUSTOM -> false;
        };
    }

    String authorizationUrl(BrokerId broker, String state) {
        return switch (broker) {
            case UPSTOX -> upstoxAuthorizationUrl(state);
            case ZERODHA -> zerodhaAuthorizationUrl(state);
            case DHAN -> dhanAuthorizationUrl(state);
            case ANGEL_ONE, CUSTOM -> throw notSupported(broker);
        };
    }

    TokenSet exchange(BrokerId broker, String code) {
        return switch (broker) {
            case UPSTOX -> exchangeUpstox(code);
            case ZERODHA -> exchangeZerodha(code);
            case DHAN -> exchangeDhan(code);
            case ANGEL_ONE, CUSTOM -> throw notSupported(broker);
        };
    }

    TokenSet refresh(BrokerId broker, char[] refreshToken) {
        if (refreshToken == null || refreshToken.length == 0) {
            throw new BrokerOAuthException("A refresh token is unavailable; reconnect the broker.");
        }
        return switch (broker) {
            case UPSTOX -> refreshUpstox(refreshToken);
            case ZERODHA -> refreshZerodha(refreshToken);
            case DHAN, ANGEL_ONE, CUSTOM -> throw new BrokerOAuthException(
                "This broker does not support token refresh; reconnect the broker."
            );
        };
    }

    boolean revoke(BrokerId broker, char[] accessToken) {
        if (broker != BrokerId.ZERODHA || !properties.getZerodha().isConfigured()) {
            return false;
        }
        String token = new String(accessToken);
        try {
            restClient.delete()
                .uri(uri(properties.getZerodha().getRevokeUri())
                    .queryParam("api_key", properties.getZerodha().getClientId())
                    .queryParam("access_token", token)
                    .build()
                    .encode()
                    .toUri())
                .header("X-Kite-Version", "3")
                .retrieve()
                .toBodilessEntity();
            return true;
        } catch (RestClientException exception) {
            return false;
        }
    }

    private String upstoxAuthorizationUrl(String state) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX);
        return uri(config.getAuthorizationUri())
            .queryParam("response_type", "code")
            .queryParam("client_id", config.getClientId())
            .queryParam("redirect_uri", config.getRedirectUri())
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString();
    }

    private String zerodhaAuthorizationUrl(String state) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA);
        return uri(config.getAuthorizationUri())
            .queryParam("v", "3")
            .queryParam("api_key", config.getClientId())
            .queryParam("redirect_params", "state=" + state)
            .build()
            .encode()
            .toUriString();
    }

    private String dhanAuthorizationUrl(String state) {
        var config = properties.getDhan();
        requireConfigured(BrokerId.DHAN);
        JsonNode response;
        try {
            response = restClient.post()
                .uri(uri(config.getAuthBaseUri() + "/app/generate-consent")
                    .queryParam("client_id", config.getClientId())
                    .build()
                    .encode()
                    .toUri())
                .header("app_id", config.getAppId())
                .header("app_secret", config.getAppSecret())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientException exception) {
            throw new BrokerOAuthException("Dhan authorization could not be started.");
        }
        String consentAppId = text(response, "consentAppId");
        if (consentAppId == null) {
            throw new BrokerOAuthException("Dhan returned an invalid consent response.");
        }
        return uri(config.getAuthBaseUri() + "/login/consentApp-login")
            .queryParam("consentAppId", consentAppId)
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString();
    }

    private TokenSet exchangeUpstox(String code) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("code", code);
        form.add("client_id", config.getClientId());
        form.add("client_secret", config.getClientSecret());
        form.add("redirect_uri", config.getRedirectUri());
        form.add("grant_type", "authorization_code");
        try {
            return tokenSet(
                BrokerId.UPSTOX,
                restClient.post()
                    .uri(config.getTokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class)
            );
        } catch (RestClientException exception) {
            throw new BrokerOAuthException("Upstox token exchange failed; start a new connection.");
        }
    }

    private TokenSet exchangeZerodha(String requestToken) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("api_key", config.getClientId());
        form.add("request_token", requestToken);
        form.add("checksum", checksum(config.getClientId(), requestToken, config.getClientSecret()));
        try {
            return tokenSet(
                BrokerId.ZERODHA,
                restClient.post()
                    .uri(config.getTokenUri())
                    .header("X-Kite-Version", "3")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class)
            );
        } catch (RestClientException exception) {
            throw new BrokerOAuthException(
                "Zerodha token exchange failed; start a new connection."
            );
        }
    }

    private TokenSet exchangeDhan(String tokenId) {
        var config = properties.getDhan();
        requireConfigured(BrokerId.DHAN);
        JsonNode response;
        try {
            response = restClient.get()
                .uri(uri(config.getAuthBaseUri() + "/app/consumeApp-consent")
                    .queryParam("tokenId", tokenId)
                    .build()
                    .encode()
                    .toUri())
                .header("app_id", config.getAppId())
                .header("app_secret", config.getAppSecret())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientException exception) {
            throw new BrokerOAuthException("Dhan token exchange failed; start a new connection.");
        }
        String returnedClientId = text(response, "dhanClientId");
        if (returnedClientId != null && !returnedClientId.equals(config.getClientId())) {
            throw new BrokerOAuthException("Dhan returned a different account identity.");
        }
        return tokenSet(BrokerId.DHAN, response);
    }

    private TokenSet refreshUpstox(char[] refreshToken) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("refresh_token", new String(refreshToken));
        form.add("client_id", config.getClientId());
        form.add("client_secret", config.getClientSecret());
        form.add("redirect_uri", config.getRedirectUri());
        form.add("grant_type", "refresh_token");
        try {
            return tokenSet(
                BrokerId.UPSTOX,
                restClient.post()
                    .uri(config.getTokenUri())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class)
            );
        } catch (RestClientException exception) {
            throw new BrokerOAuthException(
                "Upstox token refresh failed; start a new connection."
            );
        }
    }

    private TokenSet refreshZerodha(char[] refreshToken) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA);
        String refreshValue = new String(refreshToken);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("api_key", config.getClientId());
        form.add("refresh_token", refreshValue);
        form.add("checksum", checksum(
            config.getClientId(),
            refreshValue,
            config.getClientSecret()
        ));
        try {
            return tokenSet(
                BrokerId.ZERODHA,
                restClient.post()
                    .uri(config.getRefreshUri())
                    .header("X-Kite-Version", "3")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class)
            );
        } catch (RestClientException exception) {
            throw new BrokerOAuthException(
                "Zerodha token refresh failed; start a new connection."
            );
        }
    }

    private TokenSet tokenSet(BrokerId broker, JsonNode response) {
        JsonNode data = response != null && response.path("data").isObject()
            ? response.path("data")
            : response;
        String accessToken = text(data, "access_token", "accessToken");
        if (accessToken == null || accessToken.length() > 16_384) {
            throw new BrokerOAuthException(
                brokerName(broker) + " did not return a valid access token."
            );
        }
        String refreshToken = text(data, "refresh_token", "refreshToken");
        if (refreshToken != null && refreshToken.length() > 16_384) {
            throw new BrokerOAuthException(
                brokerName(broker) + " returned an invalid refresh token."
            );
        }
        Instant accessExpiry = expiry(data, broker);
        Instant refreshExpiry = optionalExpiry(data, "refresh_expires_in", "refresh_expires_at");
        return new TokenSet(
            accessToken,
            refreshToken,
            accessExpiry,
            refreshExpiry
        );
    }

    private Instant expiry(JsonNode data, BrokerId broker) {
        Instant explicit = optionalExpiry(
            data,
            "expires_in",
            "expires_at",
            "expiryTime",
            "expiry_time"
        );
        if (explicit != null) {
            return explicit;
        }
        Instant now = clock.instant();
        return switch (broker) {
            case UPSTOX -> nextDailyExpiry(now, LocalTime.of(3, 30));
            case ZERODHA -> nextDailyExpiry(now, LocalTime.of(6, 0));
            case DHAN -> now.plus(Duration.ofHours(24));
            case ANGEL_ONE, CUSTOM -> now;
        };
    }

    private Instant optionalExpiry(JsonNode data, String... names) {
        if (data == null) {
            return null;
        }
        for (String name : names) {
            JsonNode value = data.get(name);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isNumber()) {
                long number = value.asLong();
                if (name.endsWith("_in")) {
                    return number > 0 ? clock.instant().plusSeconds(number) : null;
                }
                return Instant.ofEpochMilli(number > 10_000_000_000L
                    ? number
                    : Math.multiplyExact(number, 1000L));
            }
            if (value.isTextual()) {
                String text = value.asText();
                try {
                    if (name.endsWith("_in")) {
                        return clock.instant().plusSeconds(Long.parseLong(text));
                    }
                    try {
                        return Instant.parse(text);
                    } catch (java.time.format.DateTimeParseException ignored) {
                        try {
                            return java.time.OffsetDateTime.parse(text).toInstant();
                        } catch (java.time.format.DateTimeParseException invalidOffset) {
                            return java.time.LocalDateTime.parse(
                                text,
                                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                            ).atZone(INDIA_ZONE).toInstant();
                        }
                    }
                } catch (java.time.format.DateTimeParseException
                         | NumberFormatException exception) {
                    throw new BrokerOAuthException("The broker returned invalid expiry metadata.");
                }
            }
        }
        return null;
    }

    private Instant nextDailyExpiry(Instant now, LocalTime time) {
        ZonedDateTime expiry = now.atZone(INDIA_ZONE)
            .toLocalDate()
            .atTime(time)
            .atZone(INDIA_ZONE);
        if (!expiry.toInstant().isAfter(now)) {
            expiry = expiry.plusDays(1);
        }
        return expiry.toInstant();
    }

    private String checksum(String clientId, String requestToken, String clientSecret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                (clientId + requestToken + clientSecret).getBytes(StandardCharsets.UTF_8)
            );
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.");
        }
    }

    private String text(JsonNode root, String... names) {
        if (root == null) {
            return null;
        }
        for (String name : names) {
            JsonNode value = root.get(name);
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        return null;
    }

    private void requireConfigured(BrokerId broker) {
        if (!isConfigured(broker)) {
            throw new BrokerOAuthException(
                brokerName(broker) + " authorization is not configured on this server."
            );
        }
    }

    private BrokerOAuthException notSupported(BrokerId broker) {
        return new BrokerOAuthException(
            brokerName(broker) + " does not support this authorization flow."
        );
    }

    private String brokerName(BrokerId broker) {
        return switch (broker) {
            case UPSTOX -> "Upstox";
            case ZERODHA -> "Zerodha";
            case DHAN -> "Dhan";
            case ANGEL_ONE -> "Angel One";
            case CUSTOM -> "Custom";
        };
    }

    private UriComponentsBuilder uri(String value) {
        return UriComponentsBuilder.fromUriString(Objects.requireNonNull(value));
    }

    static final class TokenSet implements AutoCloseable {
        private char[] accessToken;
        private char[] refreshToken;
        private final Instant accessExpiresAt;
        private final Instant refreshExpiresAt;

        private TokenSet(
            String accessToken,
            String refreshToken,
            Instant accessExpiresAt,
            Instant refreshExpiresAt
        ) {
            this.accessToken = accessToken.toCharArray();
            this.refreshToken = refreshToken == null ? null : refreshToken.toCharArray();
            this.accessExpiresAt = accessExpiresAt;
            this.refreshExpiresAt = refreshExpiresAt;
        }

        char[] accessToken() {
            return accessToken.clone();
        }

        char[] refreshToken() {
            return refreshToken == null ? null : refreshToken.clone();
        }

        Instant accessExpiresAt() {
            return accessExpiresAt;
        }

        Instant refreshExpiresAt() {
            return refreshExpiresAt;
        }

        @Override
        public void close() {
            java.util.Arrays.fill(accessToken, '\0');
            if (refreshToken != null) {
                java.util.Arrays.fill(refreshToken, '\0');
            }
        }
    }
}
