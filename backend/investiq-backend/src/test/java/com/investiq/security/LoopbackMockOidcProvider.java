package com.investiq.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;

final class LoopbackMockOidcProvider implements AutoCloseable {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RSAKey signingKey;
    private final RSAKey untrustedKey;
    private final String clientId = "investiq-test-" + UUID.randomUUID();
    private final String clientSecret = UUID.randomUUID().toString();
    private final Map<String, Authorization> authorizations = new ConcurrentHashMap<>();
    private final Map<String, String> subjectsByState = new ConcurrentHashMap<>();
    private HttpServer server;
    private volatile TokenVariant nextVariant = TokenVariant.VALID;
    private volatile String nextSubject = "synthetic-user";

    LoopbackMockOidcProvider() throws Exception {
        signingKey = new RSAKeyGenerator(2048)
            .keyID(UUID.randomUUID().toString())
            .generate();
        untrustedKey = new RSAKeyGenerator(2048)
            .keyID(UUID.randomUUID().toString())
            .generate();
    }

    synchronized void start() throws IOException {
        if (server != null) {
            return;
        }
        server = HttpServer.create(
            new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
            0
        );
        server.createContext("/.well-known/openid-configuration", this::discovery);
        server.createContext("/jwks", this::jwks);
        server.createContext("/authorize", this::authorize);
        server.createContext("/token", this::token);
        server.createContext("/__test/identity", this::changeIdentity);
        server.start();
    }

    String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String clientId() {
        return clientId;
    }

    String clientSecret() {
        return clientSecret;
    }

    void issueAs(String subject, TokenVariant variant) {
        nextSubject = subject;
        nextVariant = variant;
    }

    String authorizationCodeCallback(String authorizationLocation) throws Exception {
        var client = java.net.http.HttpClient.newBuilder()
            .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
            .build();
        var response = client.send(
            java.net.http.HttpRequest.newBuilder()
                .uri(java.net.URI.create(authorizationLocation))
                .GET()
                .build(),
            java.net.http.HttpResponse.BodyHandlers.discarding()
        );
        if (response.statusCode() != 302) {
            throw new IllegalStateException("Mock OIDC authorization did not redirect.");
        }
        return response.headers()
            .firstValue(HttpHeaders.LOCATION)
            .orElseThrow(() -> new IllegalStateException("Mock OIDC callback is missing."));
    }

    private void discovery(HttpExchange exchange) throws IOException {
        String base = issuer();
        respondJson(exchange, 200, Map.of(
            "issuer", base,
            "authorization_endpoint", base + "/authorize",
            "token_endpoint", base + "/token",
            "jwks_uri", base + "/jwks",
            "response_types_supported", new String[] {"code"},
            "subject_types_supported", new String[] {"public"},
            "id_token_signing_alg_values_supported", new String[] {"RS256"},
            "grant_types_supported", new String[] {"authorization_code"},
            "token_endpoint_auth_methods_supported", new String[] {"client_secret_basic"}
        ));
    }

    private void jwks(HttpExchange exchange) throws IOException {
        respondJson(exchange, 200, new JWKSet(signingKey.toPublicJWK()).toJSONObject());
    }

    private void authorize(HttpExchange exchange) throws IOException {
        Map<String, String> parameters = parseForm(exchange.getRequestURI().getRawQuery());
        String state = parameters.get("state");
        String nonce = parameters.get("nonce");
        String codeChallenge = parameters.get("code_challenge");
        String redirectUri = parameters.get("redirect_uri");
        if (!clientId.equals(parameters.get("client_id"))
            || !"code".equals(parameters.get("response_type"))
            || !"S256".equals(parameters.get("code_challenge_method"))
            || state == null
            || nonce == null
            || codeChallenge == null
            || redirectUri == null
            || !isAllowedRedirectUri(redirectUri)
            || !parameters.getOrDefault("scope", "").contains("openid")) {
            respondJson(exchange, 400, Map.of("error", "invalid_request"));
            return;
        }

        String code = UUID.randomUUID().toString();
        String subject = subjectsByState.remove(state);
        if (subject == null) {
            subject = nextSubject;
            nextSubject = "synthetic-user";
        }
        authorizations.put(code, new Authorization(
            state,
            nonce,
            codeChallenge,
            redirectUri,
            subject,
            nextVariant
        ));
        nextVariant = TokenVariant.VALID;
        String location = redirectUri + "?code=" + code + "&state=" + state;
        exchange.getResponseHeaders().set(HttpHeaders.LOCATION, location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private boolean isAllowedRedirectUri(String redirectUri) {
        try {
            URI uri = new URI(redirectUri);
            return ("https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getUserInfo() == null)
                || ("http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getPort() > 0
                    && "/login/oauth2/code/investiq".equals(uri.getPath())
                    && uri.getUserInfo() == null);
        } catch (URISyntaxException exception) {
            return false;
        }
    }

    private void changeIdentity(HttpExchange exchange) throws IOException {
        Map<String, String> parameters = parseForm(exchange.getRequestURI().getRawQuery());
        String subject = parameters.get("subject");
        String state = parameters.get("state");
        if (!"POST".equals(exchange.getRequestMethod())
            || subject == null
            || !subject.matches("[A-Za-z0-9._-]{1,80}")) {
            respondJson(exchange, 400, Map.of("error", "invalid_subject"));
            return;
        }
        if (state == null || state.isBlank()) {
            nextSubject = subject;
        } else {
            subjectsByState.put(state, subject);
        }
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
    }

    private void token(HttpExchange exchange) throws IOException {
        Map<String, String> credentials = parseBasicAuthorization(
            exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION)
        );
        Map<String, String> parameters = parseForm(new String(
            exchange.getRequestBody().readAllBytes(),
            StandardCharsets.UTF_8
        ));
        Authorization authorization = authorizations.remove(parameters.get("code"));
        String verifier = parameters.get("code_verifier");
        if (!clientId.equals(credentials.get("clientId"))
            || !clientSecret.equals(credentials.get("clientSecret"))
            || authorization == null
            || !authorization.redirectUri().equals(parameters.get("redirect_uri"))
            || !validVerifier(verifier, authorization.codeChallenge())) {
            respondJson(exchange, 400, Map.of("error", "invalid_grant"));
            return;
        }
        try {
            String idToken = createIdToken(authorization);
            respondJson(exchange, 200, Map.of(
                "access_token", UUID.randomUUID().toString(),
                "token_type", "Bearer",
                "expires_in", 300,
                "id_token", idToken
            ));
        } catch (Exception exception) {
            respondJson(exchange, 500, Map.of("error", "server_error"));
        }
    }

    private String createIdToken(Authorization authorization) throws Exception {
        String tokenIssuer = authorization.variant() == TokenVariant.INVALID_ISSUER
            ? issuer() + "/invalid"
            : issuer();
        String audience = authorization.variant() == TokenVariant.INVALID_AUDIENCE
            ? "wrong-audience"
            : clientId;
        Instant now = Instant.now();
        Instant expires = authorization.variant() == TokenVariant.EXPIRED
            ? now.minusSeconds(300)
            : now.plusSeconds(300);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .issuer(tokenIssuer)
            .subject(authorization.subject())
            .audience(audience)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(expires))
            .claim("nonce", authorization.nonce())
            .build();
        RSAKey key = authorization.variant() == TokenVariant.INVALID_SIGNATURE
            ? untrustedKey
            : signingKey;
        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT)
                .keyID(key.getKeyID())
                .build(),
            claims
        );
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private boolean validVerifier(String verifier, String expectedChallenge) {
        if (verifier == null) {
            return false;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            return challenge.equals(expectedChallenge);
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is required for the PKCE mock.", exception);
        }
    }

    private Map<String, String> parseBasicAuthorization(String header) {
        if (header == null || !header.startsWith("Basic ")) {
            return Map.of();
        }
        String decoded = new String(
            Base64.getDecoder().decode(header.substring("Basic ".length())),
            StandardCharsets.UTF_8
        );
        int separator = decoded.indexOf(':');
        if (separator < 0) {
            return Map.of();
        }
        return Map.of(
            "clientId", decoded.substring(0, separator),
            "clientSecret", decoded.substring(separator + 1)
        );
    }

    private Map<String, String> parseForm(String form) {
        if (form == null || form.isEmpty()) {
            return Map.of();
        }
        Map<String, String> values = new java.util.HashMap<>();
        for (String pair : form.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(
                URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                parts.length == 1
                    ? ""
                    : URLDecoder.decode(parts[1], StandardCharsets.UTF_8)
            );
        }
        return values;
    }

    private void respondJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] response = objectMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/json");
        exchange.sendResponseHeaders(status, response.length);
        try (var output = exchange.getResponseBody()) {
            output.write(response);
        }
    }

    @Override
    public synchronized void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        authorizations.clear();
        subjectsByState.clear();
    }

    enum TokenVariant {
        VALID,
        INVALID_ISSUER,
        INVALID_AUDIENCE,
        INVALID_SIGNATURE,
        EXPIRED
    }

    private record Authorization(
        String state,
        String nonce,
        String codeChallenge,
        String redirectUri,
        String subject,
        TokenVariant variant
    ) {
    }
}
