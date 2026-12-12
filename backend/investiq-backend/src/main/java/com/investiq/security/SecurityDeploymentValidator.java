package com.investiq.security;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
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
        if (!"oidc".equals(mode)
            || !oidcEnabled
            || !isHttpsIssuer(issuer)
            || !hasAudience) {
            throw new IllegalStateException(
                "Shared mode requires OIDC enabled with an HTTPS JWT issuer URI "
                    + "and at least one JWT audience."
            );
        }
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
            boolean validScheme = localProfile
                ? scheme.equals("http") || scheme.equals("https")
                : scheme.equals("https");
            if (!validScheme
                || host == null
                || (localProfile != localHost)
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
