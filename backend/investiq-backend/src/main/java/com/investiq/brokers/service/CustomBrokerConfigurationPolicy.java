package com.investiq.brokers.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class CustomBrokerConfigurationPolicy {
    public URI validateBaseUri(String configuredUrl, Set<String> operatorAllowedHosts) {
        try {
            URI uri = new URI(configuredUrl);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                || host == null
                || isIpLiteral(host)
                || !operatorAllowedHosts.contains(host.toLowerCase(Locale.ROOT))
                || uri.getRawUserInfo() != null
                || uri.getPort() != -1 && uri.getPort() != 443
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || hasTraversalOrBackslash(uri.getRawPath())) {
                throw new IllegalArgumentException(
                    "Custom broker must use an operator-allow-listed HTTPS host."
                );
            }
            return uri;
        } catch (URISyntaxException | NullPointerException exception) {
            throw new IllegalArgumentException("Custom broker base URL is invalid.", exception);
        }
    }

    public Map<String, String> validateEndpointPaths(Map<String, String> paths) {
        for (String required : Set.of("account", "positions", "holdings")) {
            String path = paths.get(required);
            if (!isSafePath(path)) {
                throw new IllegalArgumentException(
                    "Custom broker must define a safe " + required + " endpoint path."
                );
            }
        }
        paths.forEach((name, path) -> {
            if (!isSafePath(path)) {
                throw new IllegalArgumentException(
                    "Custom broker " + name + " endpoint path is invalid."
                );
            }
        });
        return Map.copyOf(paths);
    }

    private boolean isSafePath(String path) {
        return path != null
            && path.startsWith("/")
            && !path.startsWith("//")
            && !path.contains("://")
            && !path.contains("?")
            && !path.contains("#")
            && !hasTraversalOrBackslash(path);
    }

    private boolean hasTraversalOrBackslash(String path) {
        if (path == null) {
            return false;
        }
        if (path.contains("\\")) {
            return true;
        }
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
    }
}
