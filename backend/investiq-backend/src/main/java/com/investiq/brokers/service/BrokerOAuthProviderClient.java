package com.investiq.brokers.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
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

    boolean isConfigured(BrokerId broker, BrokerSecret secret) {
        return switch (broker) {
            case UPSTOX -> configured(
                upstoxClientId(secret),
                upstoxClientSecret(secret),
                properties.getUpstox().getRedirectUri()
            );
            case ZERODHA -> configured(
                zerodhaClientId(secret),
                zerodhaClientSecret(secret),
                properties.getZerodha().getRedirectUri()
            );
            case DHAN -> present(dhanClientId(secret))
                && present(dhanAppId(secret))
                && present(dhanAppSecret(secret))
                && validRedirectUri(properties.getDhan().getRedirectUri());
            case ANGEL_ONE, CUSTOM -> false;
        };
    }

    String authorizationUrl(BrokerId broker, String state, BrokerSecret secret) {
        return switch (broker) {
            case UPSTOX -> upstoxAuthorizationUrl(state, secret);
            case ZERODHA -> zerodhaAuthorizationUrl(state, secret);
            case DHAN -> dhanAuthorizationUrl(state, secret);
            case ANGEL_ONE, CUSTOM -> throw notSupported(broker);
        };
    }

    TokenSet exchange(BrokerId broker, String code, BrokerSecret secret) {
        return switch (broker) {
            case UPSTOX -> exchangeUpstox(code, secret);
            case ZERODHA -> exchangeZerodha(code, secret);
            case DHAN -> exchangeDhan(code, secret);
            case ANGEL_ONE, CUSTOM -> throw notSupported(broker);
        };
    }

    TokenSet refresh(BrokerId broker, char[] refreshToken, BrokerSecret secret) {
        if (refreshToken == null || refreshToken.length == 0) {
            throw new BrokerOAuthException("A refresh token is unavailable; reconnect the broker.");
        }
        return switch (broker) {
            case UPSTOX -> refreshUpstox(refreshToken, secret);
            case ZERODHA -> refreshZerodha(refreshToken, secret);
            case DHAN, ANGEL_ONE, CUSTOM -> throw new BrokerOAuthException(
                "This broker does not support token refresh; reconnect the broker."
            );
        };
    }

    boolean revoke(BrokerId broker, char[] accessToken, BrokerSecret secret) {
        if (broker != BrokerId.ZERODHA || !isConfigured(broker, secret)) {
            return false;
        }
        String token = new String(accessToken);
        try {
            restClient.delete()
                .uri(uri(properties.getZerodha().getRevokeUri())
                    .queryParam("api_key", zerodhaClientId(secret))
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

    private String upstoxAuthorizationUrl(String state, BrokerSecret secret) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX, secret);
        return uri(config.getAuthorizationUri())
            .queryParam("response_type", "code")
            .queryParam("client_id", upstoxClientId(secret))
            .queryParam("redirect_uri", config.getRedirectUri())
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString();
    }

    private String zerodhaAuthorizationUrl(String state, BrokerSecret secret) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA, secret);
        return uri(config.getAuthorizationUri())
            .queryParam("v", "3")
            .queryParam("api_key", zerodhaClientId(secret))
            .queryParam("redirect_params", "state=" + state)
            .build()
            .encode()
            .toUriString();
    }

    private String dhanAuthorizationUrl(String state, BrokerSecret secret) {
        var config = properties.getDhan();
        requireConfigured(BrokerId.DHAN, secret);
        JsonNode response;
        try {
            response = restClient.post()
                .uri(uri(config.getAuthBaseUri() + "/app/generate-consent")
                    .queryParam("client_id", dhanClientId(secret))
                    .build()
                    .encode()
                    .toUri())
                .header("app_id", dhanAppId(secret))
                .header("app_secret", dhanAppSecret(secret))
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

    private TokenSet exchangeUpstox(String code, BrokerSecret secret) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX, secret);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("code", code);
        form.add("client_id", upstoxClientId(secret));
        form.add("client_secret", upstoxClientSecret(secret));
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

    private TokenSet exchangeZerodha(String requestToken, BrokerSecret secret) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA, secret);
        var form = new LinkedMultiValueMap<String, String>();
        String clientId = zerodhaClientId(secret);
        form.add("api_key", clientId);
        form.add("request_token", requestToken);
        form.add("checksum", checksum(
            clientId,
            requestToken,
            zerodhaClientSecret(secret)
        ));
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

    private TokenSet exchangeDhan(String tokenId, BrokerSecret secret) {
        var config = properties.getDhan();
        requireConfigured(BrokerId.DHAN, secret);
        JsonNode response;
        try {
            response = restClient.get()
                .uri(uri(config.getAuthBaseUri() + "/app/consumeApp-consent")
                    .queryParam("tokenId", tokenId)
                    .build()
                    .encode()
                    .toUri())
                .header("app_id", dhanAppId(secret))
                .header("app_secret", dhanAppSecret(secret))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class);
        } catch (RestClientException exception) {
            throw new BrokerOAuthException("Dhan token exchange failed; start a new connection.");
        }
        String returnedClientId = text(response, "dhanClientId");
        if (returnedClientId != null && !returnedClientId.equals(dhanClientId(secret))) {
            throw new BrokerOAuthException("Dhan returned a different account identity.");
        }
        return tokenSet(BrokerId.DHAN, response);
    }

    private TokenSet refreshUpstox(char[] refreshToken, BrokerSecret secret) {
        var config = properties.getUpstox();
        requireConfigured(BrokerId.UPSTOX, secret);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("refresh_token", new String(refreshToken));
        form.add("client_id", upstoxClientId(secret));
        form.add("client_secret", upstoxClientSecret(secret));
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

    private TokenSet refreshZerodha(char[] refreshToken, BrokerSecret secret) {
        var config = properties.getZerodha();
        requireConfigured(BrokerId.ZERODHA, secret);
        String refreshValue = new String(refreshToken);
        var form = new LinkedMultiValueMap<String, String>();
        String clientId = zerodhaClientId(secret);
        form.add("api_key", clientId);
        form.add("refresh_token", refreshValue);
        form.add("checksum", checksum(
            clientId,
            refreshValue,
            zerodhaClientSecret(secret)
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

    private void requireConfigured(BrokerId broker, BrokerSecret secret) {
        if (!isConfigured(broker, secret)) {
            throw new BrokerOAuthException(
                brokerName(broker) + " authorization is not configured for this local user."
            );
        }
    }

    private String upstoxClientId(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_key",
            properties.getUpstox().getClientId()
        );
    }

    private String upstoxClientSecret(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_secret",
            properties.getUpstox().getClientSecret()
        );
    }

    private String zerodhaClientId(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_key",
            properties.getZerodha().getClientId()
        );
    }

    private String zerodhaClientSecret(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_secret",
            properties.getZerodha().getClientSecret()
        );
    }

    private String dhanClientId(BrokerSecret secret) {
        return configuredValue(
            secret,
            "client_id",
            properties.getDhan().getClientId()
        );
    }

    private String dhanAppId(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_key",
            properties.getDhan().getAppId()
        );
    }

    private String dhanAppSecret(BrokerSecret secret) {
        return configuredValue(
            secret,
            "api_secret",
            properties.getDhan().getAppSecret()
        );
    }

    private String configuredValue(
        BrokerSecret secret,
        String field,
        String fallback
    ) {
        if (secret == null) {
            return fallback;
        }
        char[] value = secret.credential(BrokerConfigurationService.configField(field));
        if (value == null) {
            return fallback;
        }
        try {
            return new String(value);
        } finally {
            java.util.Arrays.fill(value, '\0');
        }
    }

    private boolean configured(String clientId, String clientSecret, String redirectUri) {
        return present(clientId) && present(clientSecret) && validRedirectUri(redirectUri);
    }

    private boolean validRedirectUri(String value) {
        if (!present(value)) {
            return false;
        }
        try {
            URI redirectUri = URI.create(value);
            return redirectUri.isAbsolute() && redirectUri.getHost() != null
                && ("https".equalsIgnoreCase(redirectUri.getScheme())
                    || ("http".equalsIgnoreCase(redirectUri.getScheme())
                        && ("localhost".equalsIgnoreCase(redirectUri.getHost())
                            || "127.0.0.1".equals(redirectUri.getHost()))));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private boolean present(String value) {
        return value != null && !value.isBlank();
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
