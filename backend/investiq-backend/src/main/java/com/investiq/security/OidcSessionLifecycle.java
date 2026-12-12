package com.investiq.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Profile("shared")
public class OidcSessionLifecycle {
    static final String AUTHENTICATED_AT_ATTRIBUTE =
        OidcSessionLifecycle.class.getName() + ".authenticatedAt";

    private final Duration absoluteTimeout;

    public OidcSessionLifecycle(
        @Value("${investiq.security.session.absolute-timeout:8h}")
        Duration absoluteTimeout
    ) {
        this.absoluteTimeout = absoluteTimeout;
    }

    void markAuthenticated(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            throw new IllegalStateException("OIDC authentication did not establish a session.");
        }
        session.setAttribute(AUTHENTICATED_AT_ATTRIBUTE, Instant.now());
    }

    Filter absoluteTimeoutFilter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain filterChain
            ) throws ServletException, IOException {
                HttpSession session = request.getSession(false);
                Authentication authentication =
                    SecurityContextHolder.getContext().getAuthentication();
                if (session != null && isAuthenticated(authentication) && isExpired(session)) {
                    invalidate(session);
                    SecurityContextHolder.clearContext();
                }
                filterChain.doFilter(request, response);
            }
        };
    }

    private boolean isAuthenticated(Authentication authentication) {
        return authentication != null
            && authentication.isAuthenticated()
            && !(authentication instanceof AnonymousAuthenticationToken);
    }

    private boolean isExpired(HttpSession session) {
        try {
            Object value = session.getAttribute(AUTHENTICATED_AT_ATTRIBUTE);
            if (!(value instanceof Instant authenticatedAt)) {
                return true;
            }
            Instant now = Instant.now();
            return authenticatedAt.isAfter(now)
                || !authenticatedAt.plus(absoluteTimeout).isAfter(now);
        } catch (IllegalStateException alreadyInvalidated) {
            return true;
        }
    }

    private void invalidate(HttpSession session) {
        try {
            session.invalidate();
        } catch (IllegalStateException alreadyInvalidated) {
            // A concurrent request already invalidated this session.
        }
    }
}
