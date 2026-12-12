package com.investiq.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
@Lazy(false)
public class SecurityDeploymentValidator implements InitializingBean {
    private static final Set<String> LOCAL_HOSTS =
        Set.of("localhost", "127.0.0.1", "::1");
    private final Environment environment;
    private final List<String> allowedOrigins;

    public SecurityDeploymentValidator(Environment environment) {
        this.environment = environment;
        this.allowedOrigins = Binder.get(environment)
            .bind("investiq.security.allowed-origins", Bindable.listOf(String.class))
            .orElse(List.of());
    }

    @Override
    public void afterPropertiesSet() {
        validateDeployment();
    }

    void validateDeployment() {
        boolean localProfile = environment.acceptsProfiles(Profiles.of("local"));
        boolean sharedProfile = environment.acceptsProfiles(Profiles.of("shared"));
        if (localProfile == sharedProfile) {
            throw new IllegalStateException(
                "Activate exactly one supported security profile: local or shared."
            );
        }

        String mode = environment.getProperty("investiq.security.mode", "");
        boolean oidcEnabled = environment.getProperty(
            "investiq.security.oidc-enabled",
            Boolean.class,
            false
        );
        if (localProfile) {
            validateLocalMode(mode, oidcEnabled);
        } else {
            validateSharedMode(mode, oidcEnabled);
        }
        validateOrigins(allowedOrigins, localProfile);
    }

    private void validateLocalMode(String mode, boolean oidcEnabled) {
        String address = environment.getProperty("server.address", "");
        if (!"local".equals(mode)
            || oidcEnabled
            || !address.equals("127.0.0.1")) {
            throw new IllegalStateException(
                "Local mode requires local security, OIDC disabled, and server.address "
                    + "set to the literal loopback address 127.0.0.1."
            );
        }
    }

    private void validateSharedMode(String mode, boolean oidcEnabled) {
        String issuer = environment.getProperty(
            "spring.security.oauth2.resourceserver.jwt.issuer-uri",
            ""
        );
        List<String> audiences = Binder.get(environment)
            .bind(
                "spring.security.oauth2.resourceserver.jwt.audiences",
                Bindable.listOf(String.class)
            )
            .orElse(List.of());
        boolean hasAudience = audiences.stream()
            .anyMatch(audience -> audience != null && !audience.isBlank());
        String clientId = environment.getProperty(
            "spring.security.oauth2.client.registration.investiq.client-id",
            ""
        );
        String clientSecret = environment.getProperty(
            "spring.security.oauth2.client.registration.investiq.client-secret",
            ""
        );
        String clientIssuer = environment.getProperty(
            "spring.security.oauth2.client.provider.investiq.issuer-uri",
            ""
        );
        String frontendUrl = environment.getProperty("investiq.security.frontend-url", "");
        String redirectUri = environment.getProperty(
            "spring.security.oauth2.client.registration.investiq.redirect-uri",
            ""
        );
        boolean secureCookie = environment.getProperty(
            "server.servlet.session.cookie.secure",
            Boolean.class,
            false
        );
        boolean httpOnlyCookie = environment.getProperty(
            "server.servlet.session.cookie.http-only",
            Boolean.class,
            false
        );
        String cookieName = environment.getProperty(
            "server.servlet.session.cookie.name",
            ""
        );
        String cookiePath = environment.getProperty(
            "server.servlet.session.cookie.path",
            ""
        );
        String cookieDomain = environment.getProperty(
            "server.servlet.session.cookie.domain",
            ""
        );
        String sameSite = environment.getProperty(
            "server.servlet.session.cookie.same-site",
            ""
        );
        List<String> trackingModes = Binder.get(environment)
            .bind(
                "server.servlet.session.tracking-modes",
                Bindable.listOf(String.class)
            )
            .orElse(List.of());
        Duration idleTimeout = configuredDuration("server.servlet.session.timeout");
        Duration absoluteTimeout =
            configuredDuration("investiq.security.session.absolute-timeout");
        if (!"oidc".equals(mode)
            || !oidcEnabled
            || !isValidSharedIssuer(issuer)
            || !hasAudience
            || clientId.isBlank()
            || clientSecret.isBlank()
            || !issuer.equals(clientIssuer)
            || !isConfiguredFrontendUrl(frontendUrl)
            || !isSecureOidcRedirectUri(redirectUri)
            || !secureCookie
            || !httpOnlyCookie
            || !"INVESTIQSESSION".equals(cookieName)
            || !"/".equals(cookiePath)
            || (cookieDomain != null && !cookieDomain.isBlank())
            || !Set.of("lax", "strict", "none").contains(sameSite.toLowerCase(Locale.ROOT))
            || trackingModes.size() != 1
            || !"cookie".equalsIgnoreCase(trackingModes.get(0))
            || !isPositive(idleTimeout)
            || !isLongerThan(absoluteTimeout, idleTimeout)) {
            throw new IllegalStateException(
                "Shared mode requires OIDC enabled with an HTTPS JWT issuer URI "
                    + "and a JWT audience, a configured confidential OIDC client, an approved "
                    + "frontend URL, a fixed secure callback, and secure HttpOnly "
                    + "cookie-only session settings with a valid idle and absolute lifetime."
            );
        }
    }

    private Duration configuredDuration(String property) {
        String value = environment.getProperty(property, "");
        if (value.isBlank()) {
            return null;
        }
        try {
            return DurationStyle.detectAndParse(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private boolean isPositive(Duration duration) {
        return duration != null && !duration.isZero() && !duration.isNegative();
    }

    private boolean isLongerThan(Duration absoluteTimeout, Duration idleTimeout) {
        return isPositive(absoluteTimeout)
            && isPositive(idleTimeout)
            && absoluteTimeout.compareTo(idleTimeout) > 0;
    }

    private boolean isValidSharedIssuer(String issuer) {
        if (isHttpsIssuer(issuer)) {
            return true;
        }
        if (!environment.acceptsProfiles(Profiles.of("test"))
            || !environment.getProperty(
                "investiq.security.mock-oidc-enabled",
                Boolean.class,
                false
            )) {
            return false;
        }
        URI uri = parseUri(issuer, "mock OIDC issuer URI");
        return "http".equalsIgnoreCase(uri.getScheme())
            && "127.0.0.1".equals(uri.getHost())
            && uri.getPort() > 0
            && uri.getUserInfo() == null
            && uri.getQuery() == null
            && uri.getFragment() == null
            && (uri.getPath() == null || uri.getPath().isEmpty());
    }

    private boolean isConfiguredFrontendUrl(String frontendUrl) {
        if (frontendUrl == null || frontendUrl.isBlank()) {
            return false;
        }
        URI uri = parseUri(frontendUrl, "frontend URL");
        String configuredOrigin = uri.getScheme() + "://" + uri.getAuthority();
        return uri.getUserInfo() == null
            && uri.getQuery() == null
            && uri.getFragment() == null
            && (uri.getPath() == null || uri.getPath().isEmpty())
            && allowedOrigins.contains(configuredOrigin);
    }

    private boolean isSecureOidcRedirectUri(String redirectUri) {
        if (redirectUri == null || redirectUri.isBlank()) {
            return false;
        }
        URI uri = parseUri(redirectUri, "OIDC redirect URI");
        boolean secureTransport = "https".equalsIgnoreCase(uri.getScheme())
            || isTestLoopbackHttpUri(uri);
        return secureTransport
            && uri.getHost() != null
            && uri.getUserInfo() == null
            && uri.getQuery() == null
            && uri.getFragment() == null
            && "/login/oauth2/code/investiq".equals(uri.getPath());
    }

    private void validateOrigins(List<String> origins, boolean localProfile) {
        List<String> configured = origins.stream()
            .map(String::trim)
            .filter(origin -> !origin.isEmpty())
            .toList();
        if (configured.isEmpty()) {
            throw new IllegalStateException(
                "At least one explicit frontend origin must be configured."
            );
        }

        for (String origin : configured) {
            URI uri = parseUri(origin, "frontend origin");
            String host = normalizedHost(uri.getHost());
            String scheme = uri.getScheme() == null
                ? ""
                : uri.getScheme().toLowerCase(Locale.ROOT);
            boolean localHost = host != null && LOCAL_HOSTS.contains(host);
            boolean testLoopbackOrigin = "http".equals(scheme)
                && isTestLoopbackHttpUri(uri);
            boolean validScheme = localProfile
                ? scheme.equals("http") || scheme.equals("https")
                : scheme.equals("https") || testLoopbackOrigin;
            boolean validHost = localProfile
                ? localHost
                : !localHost || testLoopbackOrigin;
            if (!validScheme
                || host == null
                || !validHost
                || uri.getUserInfo() != null
                || uri.getQuery() != null
                || uri.getFragment() != null
                || (uri.getPath() != null && !uri.getPath().isEmpty())) {
                throw new IllegalStateException(
                    "Frontend origins must be explicit, valid origins suitable for the "
                        + (localProfile ? "local" : "shared")
                        + " security profile."
                );
            }
        }
    }

    private boolean isHttpsIssuer(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            return false;
        }
        URI uri = parseUri(issuer, "OIDC issuer URI");
        return "https".equals(uri.getScheme())
            && uri.getHost() != null
            && uri.getUserInfo() == null
            && uri.getQuery() == null
            && uri.getFragment() == null;
    }

    private boolean isTestLoopbackHttpUri(URI uri) {
        return environment.acceptsProfiles(Profiles.of("test"))
            && environment.getProperty(
                "investiq.security.mock-oidc-enabled",
                Boolean.class,
                false
            )
            && "http".equalsIgnoreCase(uri.getScheme())
            && uri.getHost() != null
            && LOCAL_HOSTS.contains(normalizedHost(uri.getHost()))
            && uri.getPort() > 0
            && uri.getUserInfo() == null
            && uri.getQuery() == null
            && uri.getFragment() == null;
    }

    private URI parseUri(String value, String label) {
        try {
            return new URI(value);
        } catch (URISyntaxException exception) {
            throw new IllegalStateException("Configured " + label + " is invalid.", exception);
        }
    }

    private String normalizedHost(String host) {
        if (host == null) {
            return null;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            return normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }
}
