package com.investiq.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

final class LocalLoopbackAuthenticationFilter extends OncePerRequestFilter {
    private static final List<SimpleGrantedAuthority> LOCAL_AUTHORITIES =
        List.of(new SimpleGrantedAuthority("ROLE_USER"));
    private final List<String> allowedOrigins;

    LocalLoopbackAuthenticationFilter(List<String> allowedOrigins) {
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        if (!isProtectedPath(request.getRequestURI(), request.getContextPath())
            || hasExistingAuthentication()) {
            filterChain.doFilter(request, response);
            return;
        }

        if (isApprovedLocalRequest(request)) {
            SecurityContextHolder.getContext().setAuthentication(
                new PreAuthenticatedAuthenticationToken(
                    "local-user",
                    null,
                    LOCAL_AUTHORITIES
                )
            );
        }
        filterChain.doFilter(request, response);
    }

    private boolean isApprovedLocalRequest(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        return isLoopbackAddress(request.getRemoteAddr())
            && isLoopbackHost(request.getServerName())
            && request.getHeader("Host") != null
            && (origin != null && allowedOrigins.contains(origin)
                || isStatefulBrokerCallback(request));
    }

    private boolean isStatefulBrokerCallback(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod())) {
            return false;
        }
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (!path.matches(
            "/api/v1/brokers/(UPSTOX|ZERODHA|DHAN)/oauth/callback"
        )) {
            return false;
        }
        String state = request.getParameter("state");
        return state != null && !state.isBlank() && state.length() <= 256;
    }

    private boolean isProtectedPath(String requestUri, String contextPath) {
        String path = contextPath != null && !contextPath.isEmpty()
            && requestUri.startsWith(contextPath)
                ? requestUri.substring(contextPath.length())
                : requestUri;
        return path.startsWith("/api/") || path.startsWith("/actuator/");
    }

    private boolean hasExistingAuthentication() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null
            && authentication.isAuthenticated()
            && !(authentication instanceof AnonymousAuthenticationToken);
    }

    private boolean isLoopbackAddress(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException exception) {
            return false;
        }
    }

    private boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.equals("localhost")
            || normalized.equals("127.0.0.1")
            || normalized.equals("::1");
    }
}
