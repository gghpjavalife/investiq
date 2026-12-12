package com.investiq.security;

import com.investiq.shared.dto.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthenticationController {
    private final String mode;

    public AuthenticationController(
        @Value("${investiq.security.mode}") String mode
    ) {
        this.mode = mode;
    }

    @GetMapping("/session")
    public ApiResponse<AuthenticationSessionResponse> session(
        Authentication authentication
    ) {
        boolean authenticated = authentication != null
            && authentication.isAuthenticated()
            && !(authentication instanceof AnonymousAuthenticationToken);
        String storageScope = authenticated
            ? AuthenticationStorageScope.resolve(mode, authentication)
            : null;
        return ApiResponse.success(new AuthenticationSessionResponse(
            authenticated,
            mode,
            storageScope
        ));
    }

    @GetMapping("/csrf")
    public ApiResponse<CsrfTokenResponse> csrf(CsrfToken csrfToken) {
        return ApiResponse.success(new CsrfTokenResponse(
            csrfToken.getHeaderName(),
            csrfToken.getToken()
        ));
    }
}
