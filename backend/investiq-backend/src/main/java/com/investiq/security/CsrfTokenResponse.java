package com.investiq.security;

public record CsrfTokenResponse(String headerName, String token) {
}
