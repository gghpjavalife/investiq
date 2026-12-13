package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerCallbackConfiguration;
import com.investiq.brokers.model.BrokerId;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "investiq.brokers.oauth")
public class BrokerOAuthProperties {
    private String frontendReturnUri = "http://localhost:4200/dashboard";
    private final Upstox upstox = new Upstox();
    private final Zerodha zerodha = new Zerodha();
    private final Dhan dhan = new Dhan();

    public String getFrontendReturnUri() {
        return frontendReturnUri;
    }

    public void setFrontendReturnUri(String frontendReturnUri) {
        this.frontendReturnUri = frontendReturnUri;
    }

    public Upstox getUpstox() {
        return upstox;
    }

    public Zerodha getZerodha() {
        return zerodha;
    }

    public Dhan getDhan() {
        return dhan;
    }

    BrokerCallbackConfiguration callbackConfiguration(BrokerId broker) {
        if (broker != BrokerId.UPSTOX
            && broker != BrokerId.ZERODHA
            && broker != BrokerId.DHAN) {
            return new BrokerCallbackConfiguration(
                BrokerCallbackConfiguration.CallbackStatus.NOT_APPLICABLE,
                null
            );
        }

        String redirectUri = switch (broker) {
            case UPSTOX -> upstox.getRedirectUri();
            case ZERODHA -> zerodha.getRedirectUri();
            case DHAN -> dhan.getRedirectUri();
            case ANGEL_ONE, CUSTOM -> throw new IllegalStateException(
                "Non-callback broker passed callback applicability check."
            );
        };
        if (!present(redirectUri)) {
            return new BrokerCallbackConfiguration(
                BrokerCallbackConfiguration.CallbackStatus.MISSING,
                null
            );
        }
        if (!isValidRedirectUri(redirectUri)) {
            return new BrokerCallbackConfiguration(
                BrokerCallbackConfiguration.CallbackStatus.INVALID,
                null
            );
        }

        URI uri = URI.create(redirectUri);
        String expectedPath = "/api/v1/brokers/" + broker.name() + "/oauth/callback";
        if (uri.getPort() == 0
            || uri.getPort() > 65535
            || uri.getUserInfo() != null
            || uri.getRawQuery() != null
            || uri.getRawFragment() != null
            || !expectedPath.equals(uri.getRawPath())) {
            return new BrokerCallbackConfiguration(
                BrokerCallbackConfiguration.CallbackStatus.INVALID,
                null
            );
        }
        return new BrokerCallbackConfiguration(
            BrokerCallbackConfiguration.CallbackStatus.AVAILABLE,
            redirectUri
        );
    }

    boolean isValidRedirectUri(String value) {
        return absoluteUri(value);
    }

    public static class Upstox {
        private String clientId = "";
        private String clientSecret = "";
        private String redirectUri = "";
        private String apiBaseUri = "https://api.upstox.com/v2";
        private String authorizationUri =
            "https://api.upstox.com/v2/login/authorization/dialog";
        private String tokenUri =
            "https://api.upstox.com/v2/login/authorization/token";

        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getRedirectUri() { return redirectUri; }
        public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
        public String getApiBaseUri() { return apiBaseUri; }
        public void setApiBaseUri(String apiBaseUri) { this.apiBaseUri = apiBaseUri; }
        public String getAuthorizationUri() { return authorizationUri; }
        public void setAuthorizationUri(String authorizationUri) {
            this.authorizationUri = authorizationUri;
        }
        public String getTokenUri() { return tokenUri; }
        public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }

        boolean isConfigured() {
            return present(clientId) && present(clientSecret) && absoluteUri(redirectUri);
        }
    }

    public static class Zerodha {
        private String clientId = "";
        private String clientSecret = "";
        private String redirectUri = "";
        private String apiBaseUri = "https://api.kite.trade";
        private String authorizationUri = "https://kite.zerodha.com/connect/login";
        private String tokenUri = "https://api.kite.trade/session/token";
        private String refreshUri = "https://api.kite.trade/session/refresh_token";
        private String revokeUri = "https://api.kite.trade/session/token";

        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getRedirectUri() { return redirectUri; }
        public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
        public String getApiBaseUri() { return apiBaseUri; }
        public void setApiBaseUri(String apiBaseUri) { this.apiBaseUri = apiBaseUri; }
        public String getAuthorizationUri() { return authorizationUri; }
        public void setAuthorizationUri(String authorizationUri) {
            this.authorizationUri = authorizationUri;
        }
        public String getTokenUri() { return tokenUri; }
        public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }
        public String getRefreshUri() { return refreshUri; }
        public void setRefreshUri(String refreshUri) { this.refreshUri = refreshUri; }
        public String getRevokeUri() { return revokeUri; }
        public void setRevokeUri(String revokeUri) { this.revokeUri = revokeUri; }

        boolean isConfigured() {
            return present(clientId) && present(clientSecret) && absoluteUri(redirectUri);
        }
    }

    public static class Dhan {
        private String clientId = "";
        private String appId = "";
        private String appSecret = "";
        private String redirectUri = "";
        private String authBaseUri = "https://auth.dhan.co";
        private String apiBaseUri = "https://api.dhan.co/v2";

        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getAppId() { return appId; }
        public void setAppId(String appId) { this.appId = appId; }
        public String getAppSecret() { return appSecret; }
        public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
        public String getRedirectUri() { return redirectUri; }
        public void setRedirectUri(String redirectUri) { this.redirectUri = redirectUri; }
        public String getAuthBaseUri() { return authBaseUri; }
        public void setAuthBaseUri(String authBaseUri) { this.authBaseUri = authBaseUri; }
        public String getApiBaseUri() { return apiBaseUri; }
        public void setApiBaseUri(String apiBaseUri) { this.apiBaseUri = apiBaseUri; }

        boolean isConfigured() {
            return present(clientId) && present(appId) && present(appSecret)
                && absoluteUri(redirectUri);
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean absoluteUri(String value) {
        if (!present(value)) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return uri.isAbsolute() && uri.getHost() != null
                && ("https".equalsIgnoreCase(uri.getScheme())
                    || ("http".equalsIgnoreCase(uri.getScheme())
                        && ("localhost".equalsIgnoreCase(uri.getHost())
                            || "127.0.0.1".equals(uri.getHost()))));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
