package com.investiq.security;

import java.time.Instant;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("test")
@RequestMapping("/api/v1/test/browser")
class BffBrowserTestController {
    private final AuthenticatedOwnerResolver owners;

    BffBrowserTestController(AuthenticatedOwnerResolver owners) {
        this.owners = owners;
    }

    @GetMapping("/owner/{expectedScope}")
    ResponseEntity<Map<String, String>> owner(
        Authentication authentication,
        @PathVariable String expectedScope
    ) {
        String verifiedScope = owners.resolve(authentication);
        if (!verifiedScope.equals(expectedScope)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(Map.of("scope", verifiedScope));
    }

    @PostMapping("/session/expire-absolute")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void expireAbsoluteSession(jakarta.servlet.http.HttpSession session) {
        session.setAttribute(
            OidcSessionLifecycle.AUTHENTICATED_AT_ATTRIBUTE,
            Instant.now().minusSeconds(9 * 60 * 60)
        );
    }

    @PostMapping("/session/expire-idle")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void expireIdleSession(jakarta.servlet.http.HttpSession session) {
        session.setMaxInactiveInterval(1);
    }
}
