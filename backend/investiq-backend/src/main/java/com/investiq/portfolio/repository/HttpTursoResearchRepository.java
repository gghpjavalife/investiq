package com.investiq.portfolio.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.service.TursoResearchProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class HttpTursoResearchRepository implements TursoResearchRepository {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(HttpTursoResearchRepository.class);
    private static final String ACTIVE_BATCH_QUERY = "active-batch";
    private static final String SCANNER_FEATURES_QUERY = "scanner-features";
    private static final String STOCK_ENRICHMENT_QUERY = "stock-enrichment";
    private static final String AI_THESIS_QUERY = "ai-thesis";

    private final TursoResearchProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper
    ) {
        this(properties, objectMapper, HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build());
    }

    HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper,
        HttpClient httpClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public Map<String, HoldingResearchEnrichment> findForHoldings(List<String> symbols) {
        List<HoldingResearchIdentity> identities = symbols == null
            ? List.of()
            : symbols.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(symbol -> new HoldingResearchIdentity(symbol, null, null))
                .toList();
        return findForResearchIdentities(identities);
    }

    @Override
    public Map<String, HoldingResearchEnrichment> findForResearchIdentities(
        List<HoldingResearchIdentity> identities
    ) {
        if (identities == null || identities.isEmpty()) {
            return Map.of();
        }
        String configurationFailure = missingConfigurationCode();
        if (configurationFailure != null) {
            logFailure("MISSING_CONFIGURATION", null, ACTIVE_BATCH_QUERY, configurationFailure);
            return failedLookups(identities);
        }
        List<HoldingResearchIdentity> normalized = identities.stream()
            .filter(value -> value != null && value.symbol() != null
                && !value.symbol().isBlank())
            .map(value -> new HoldingResearchIdentity(
                value.symbol().trim().toUpperCase(Locale.ROOT),
                value.exchange() == null
                    ? null
                    : value.exchange().trim().toUpperCase(Locale.ROOT),
                value.instrumentKey()
            ))
            .distinct()
            .limit(Math.max(1, properties.readLimit()))
            .toList();
        if (normalized.isEmpty()) {
            return Map.of();
        }
        try {
            JsonNode meta = execute(
                ACTIVE_BATCH_QUERY,
                "SELECT active_batch_id, published_at_ist FROM equity_scanner_meta "
                    + "WHERE universe_key = ? LIMIT 1",
                List.of("ALL_NSE_BSE")
            );
            String batchId = firstText(meta, "active_batch_id");
            String publishedAt = firstText(meta, "published_at_ist");
            if (batchId == null || batchId.isBlank()) {
                LOGGER.info(
                    "turso_research_lookup_result category=RESEARCH_RECORD_MISSING "
                        + "httpStatus=200 queryId={} errorCode=NO_ACTIVE_BATCH",
                    ACTIVE_BATCH_QUERY
                );
                return Map.of();
            }
            List<String> tickerSymbols = normalized.stream()
                .map(HoldingResearchIdentity::symbol)
                .distinct()
                .toList();
            String placeholders = String.join(",", tickerSymbols.stream().map(value -> "?").toList());
            JsonNode rows = execute(
                SCANNER_FEATURES_QUERY,
                "SELECT instrument_key, ticker, exchange, sector, is_fno, "
                    + "ltp, change_pct, adx_14, choppiness_14, piotroski_f, altman_z, "
                    + "promoter_pledge_pct, positive_checks, horizon_tag, "
                    + "return_1d_pct, return_1m_pct, return_3m_pct, is_locked, "
                    + "row_payload_json, updated_at FROM equity_scanner_features "
                    + "WHERE batch_id = ? AND universe_key = ? "
                    + "AND ticker IN (" + placeholders + ") LIMIT ?",
                withArgs(List.of(batchId, "ALL_NSE_BSE"), tickerSymbols, List.of(properties.readLimit()))
            );
            Map<String, String> aiReviews = loadAiReviews(rows);
            Map<String, String> stockEnrichment = loadStockEnrichment(rows);
            Map<String, HoldingResearchEnrichment> result = new LinkedHashMap<>();
            for (JsonNode row : rows) {
                String ticker = text(row, "ticker");
                String rowExchange = text(row, "exchange");
                String rowKey = text(row, "instrument_key");
                boolean identityMatches = normalized.stream()
                    .anyMatch(identity ->
                        ticker != null
                        && ticker.equalsIgnoreCase(identity.symbol())
                        && (identity.exchange() == null
                            || identity.exchange().isBlank()
                            || rowExchange == null
                            || rowExchange.equalsIgnoreCase(identity.exchange()))
                        && (identity.instrumentKey() == null
                            || identity.instrumentKey().isBlank()
                            || identity.instrumentKey().equalsIgnoreCase(rowKey)));
                if (!identityMatches) {
                    continue;
                }
                HoldingResearchEnrichment enrichment = parseRow(
                    row,
                    aiReviews.get(text(row, "instrument_key")),
                    stockEnrichment.get(text(row, "instrument_key")),
                    batchId,
                    publishedAt
                );
                if (ticker != null && enrichment != null) {
                    result.put(ticker.toUpperCase(Locale.ROOT), enrichment);
                }
            }
            if (result.isEmpty()) {
                LOGGER.info(
                    "turso_research_lookup_result category=RESEARCH_RECORD_MISSING "
                        + "httpStatus=200 queryId={} errorCode=NO_MATCHING_RECORDS",
                    SCANNER_FEATURES_QUERY
                );
            }
            return result;
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return failedLookups(identities);
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                "research-lookup",
                "UNEXPECTED_LOOKUP_ERROR"
            );
            return failedLookups(identities);
        }
    }

    private String missingConfigurationCode() {
        boolean missingUrl = properties.databaseUrl() == null
            || properties.databaseUrl().isBlank();
        boolean missingToken = properties.authToken() == null
            || properties.authToken().isBlank();
        if (missingUrl && missingToken) {
            return "DATABASE_URL_AND_AUTH_TOKEN_MISSING";
        }
        if (missingUrl) {
            return "DATABASE_URL_MISSING";
        }
        return missingToken ? "AUTH_TOKEN_MISSING" : null;
    }

    private Map<String, HoldingResearchEnrichment> failedLookups(
        List<HoldingResearchIdentity> identities
    ) {
        Map<String, HoldingResearchEnrichment> failed = new LinkedHashMap<>();
        for (HoldingResearchIdentity identity : identities) {
            if (identity != null && identity.symbol() != null) {
                failed.put(
                    identity.symbol().trim().toUpperCase(Locale.ROOT),
                    HoldingResearchEnrichment.lookupFailed()
                );
            }
        }
        return failed;
    }

    private JsonNode execute(String queryId, String sql, List<Object> args)
        throws TursoQueryFailure {
        final URI endpoint;
        try {
            endpoint = tursoEndpoint(properties.databaseUrl());
        } catch (IllegalArgumentException exception) {
            throw new TursoQueryFailure(
                "INVALID_CONFIGURATION",
                null,
                queryId,
                "INVALID_DATABASE_URL",
                exception
            );
        }
        List<Map<String, Object>> hranaArgs = args.stream()
            .map(this::hranaValue)
            .toList();
        Map<String, Object> statement = Map.of("sql", sql, "args", hranaArgs);
        Map<String, Object> body = Map.of(
            "requests",
            List.of(Map.of("type", "execute", "stmt", statement), Map.of("type", "close"))
        );
        final String requestBody;
        try {
            requestBody = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException exception) {
            throw new TursoQueryFailure(
                "INTERNAL_FAILURE", null, queryId, "REQUEST_SERIALIZATION_ERROR", exception
            );
        }
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + properties.authToken())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();
        } catch (IllegalArgumentException exception) {
            throw new TursoQueryFailure(
                "INVALID_CONFIGURATION", null, queryId, "INVALID_HTTP_REQUEST", exception
            );
        }

        final HttpResponse<String> response;
        try {
            response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString()
            );
        } catch (HttpTimeoutException exception) {
            throw new TursoQueryFailure(
                "NETWORK_TIMEOUT", null, queryId, "HTTP_TIMEOUT", exception
            );
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TursoQueryFailure(
                "NETWORK_FAILURE", null, queryId, "REQUEST_INTERRUPTED", exception
            );
        } catch (IOException exception) {
            String errorCode = hasCause(exception, UnknownHostException.class)
                ? "HOST_RESOLUTION_FAILED"
                : hasCause(exception, ConnectException.class)
                    ? "CONNECTION_FAILED"
                    : "NETWORK_IO_ERROR";
            throw new TursoQueryFailure(
                "NETWORK_FAILURE", null, queryId, errorCode, exception
            );
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            int status = response.statusCode();
            String category = status == 401 || status == 403
                ? "AUTHENTICATION_FAILURE"
                : "HTTP_PROVIDER_FAILURE";
            throw new TursoQueryFailure(
                category, status, queryId, "HTTP_" + status, null
            );
        }

        final JsonNode payload;
        try {
            payload = objectMapper.readTree(response.body());
        } catch (JsonProcessingException exception) {
            throw new TursoQueryFailure(
                "RESPONSE_PROTOCOL_FAILURE",
                response.statusCode(),
                queryId,
                "INVALID_JSON_RESPONSE",
                exception
            );
        }
        if (payload == null) {
            throw new TursoQueryFailure(
                "RESPONSE_PROTOCOL_FAILURE",
                response.statusCode(),
                queryId,
                "EMPTY_JSON_RESPONSE",
                null
            );
        }
        JsonNode results = payload.path("results");
        if (!results.isArray() || results.isEmpty()) {
            throw new TursoQueryFailure(
                "RESPONSE_PROTOCOL_FAILURE",
                response.statusCode(),
                queryId,
                "MISSING_QUERY_RESULT",
                null
            );
        }
        JsonNode first = results.get(0);
        if ("error".equalsIgnoreCase(first.path("type").asText())) {
            String providerCode = sanitizeTursoErrorCode(
                first.path("error").path("code").asText("")
            );
            String category = switch (providerCode) {
                case "SQLITE_AUTH" -> "AUTHENTICATION_FAILURE";
                case "SQLITE_ERROR", "SQLITE_SCHEMA" -> "SQL_SCHEMA_MISMATCH";
                default -> "HTTP_PROVIDER_FAILURE";
            };
            throw new TursoQueryFailure(
                category,
                response.statusCode(),
                queryId,
                providerCode,
                null
            );
        }
        JsonNode result = first.path("response").path("result");
        if (!result.path("cols").isArray() || !result.path("rows").isArray()) {
            throw new TursoQueryFailure(
                "RESPONSE_PROTOCOL_FAILURE",
                response.statusCode(),
                queryId,
                "INVALID_QUERY_RESULT",
                null
            );
        }
        return parseRows(result);
    }

    private boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }

    private String sanitizeTursoErrorCode(String code) {
        return switch (code.trim().toUpperCase(Locale.ROOT)) {
            case "SQLITE_AUTH" -> "SQLITE_AUTH";
            case "SQLITE_ERROR" -> "SQLITE_ERROR";
            case "SQLITE_SCHEMA" -> "SQLITE_SCHEMA";
            case "SQLITE_BUSY" -> "SQLITE_BUSY";
            case "SQLITE_INTERRUPT" -> "SQLITE_INTERRUPT";
            default -> "TURSO_QUERY_ERROR";
        };
    }

    private void logFailure(
        String category,
        Integer httpStatus,
        String queryId,
        String errorCode
    ) {
        LOGGER.warn(
            "turso_research_lookup_failure category={} httpStatus={} queryId={} errorCode={}",
            category,
            httpStatus == null ? "none" : httpStatus,
            queryId,
            errorCode
        );
    }

    private static final class TursoQueryFailure extends Exception {
        private final String category;
        private final Integer httpStatus;
        private final String queryId;
        private final String errorCode;

        private TursoQueryFailure(
            String category,
            Integer httpStatus,
            String queryId,
            String errorCode,
            Throwable cause
        ) {
            super(cause);
            this.category = category;
            this.httpStatus = httpStatus;
            this.queryId = queryId;
            this.errorCode = errorCode;
        }

        String category() {
            return category;
        }

        Integer httpStatus() {
            return httpStatus;
        }

        String queryId() {
            return queryId;
        }

        String errorCode() {
            return errorCode;
        }
    }

    private JsonNode parseRows(JsonNode result) {
        ArrayNodeBuilder builder = new ArrayNodeBuilder(objectMapper);
        JsonNode cols = result.path("cols");
        JsonNode rows = result.path("rows");
        if (!cols.isArray() || !rows.isArray()) {
            return builder.build();
        }

        for (JsonNode row : rows) {
            com.fasterxml.jackson.databind.node.ObjectNode object = objectMapper.createObjectNode();
            for (int i = 0; i < cols.size() && i < row.size(); i++) {
                String name = cols.get(i).path("name").asText();
                JsonNode cell = row.get(i);
                String type = cell.path("type").asText();
                if ("null".equals(type)) {
                    object.putNull(name);
                } else if ("integer".equals(type)) {
                    object.put(name, cell.path("value").asText());
                } else if ("float".equals(type)) {
                    object.put(name, cell.path("value").doubleValue());
                } else {
                    object.put(name, cell.path("value").asText());
                }
            }
            builder.add(object);
        }
        return builder.build();
    }

    private Map<String, String> loadStockEnrichment(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.isEmpty()
            || properties.analyticsToken() == null
            || properties.analyticsToken().isBlank()) {
            return Map.of();
        }
        List<String> keys = new ArrayList<>();
        for (JsonNode row : rows) {
            String instrumentKey = text(row, "instrument_key");
            String ticker = text(row, "ticker");
            String exchange = text(row, "exchange");
            if (instrumentKey == null || ticker == null) {
                continue;
            }
            String key = stage3CacheKey(
                instrumentKey,
                ticker,
                exchange == null ? "" : exchange,
                properties.analyticsToken()
            );
            if (!keys.contains(key)) {
                keys.add(key);
            }
        }
        if (keys.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        try {
            for (int start = 0; start < keys.size(); start += 400) {
                List<String> batch = keys.subList(start, Math.min(start + 400, keys.size()));
                String placeholders = String.join(",", batch.stream().map(value -> "?").toList());
                JsonNode records = execute(
                    STOCK_ENRICHMENT_QUERY,
                    "SELECT enrichment_key, enrichment_json, fetched_at "
                        + "FROM equity_stock_enrichment "
                        + "WHERE enrichment_key IN (" + placeholders + ") LIMIT ?",
                    withArgs(List.of(), batch, List.of(batch.size()))
                );
                for (JsonNode record : records) {
                    String key = text(record, "enrichment_key");
                    String json = text(record, "enrichment_json");
                    if (key != null && json != null) {
                        result.put(key, json);
                    }
                }
            }
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return Map.of();
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                STOCK_ENRICHMENT_QUERY,
                "UNEXPECTED_LOOKUP_ERROR"
            );
            return Map.of();
        }
        Map<String, String> byInstrument = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String instrumentKey = text(row, "instrument_key");
            String ticker = text(row, "ticker");
            String exchange = text(row, "exchange");
            if (instrumentKey == null || ticker == null) {
                continue;
            }
            String key = stage3CacheKey(
                instrumentKey,
                ticker,
                exchange == null ? "" : exchange,
                properties.analyticsToken()
            );
            String json = result.get(key);
            if (json != null) {
                byInstrument.put(instrumentKey, json);
            }
        }
        return byInstrument;
    }

    private static String stage3CacheKey(
        String instrumentKey,
        String symbol,
        String exchange,
        String accessToken
    ) {
        try {
            String tokenFingerprint = sha256(accessToken);
            String identity = String.join("\n",
                instrumentKey.trim().toUpperCase(Locale.ROOT).replace(":", "|"),
                symbol.trim().toUpperCase(Locale.ROOT),
                exchange.trim().toUpperCase(Locale.ROOT),
                tokenFingerprint
            );
            return sha256(identity);
        } catch (NoSuchAlgorithmException exception) {
            return "";
        }
    }

    private static String sha256(String value) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte item : hash) {
            result.append(String.format("%02x", item));
        }
        return result.toString();
    }

    private Map<String, String> loadAiReviews(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return Map.of();
        }
        List<String> instrumentKeys = new ArrayList<>();
        for (JsonNode row : rows) {
            String key = text(row, "instrument_key");
            if (key != null && !key.isBlank() && !instrumentKeys.contains(key)) {
                instrumentKeys.add(key);
            }
        }
        if (instrumentKeys.isEmpty()) {
            return Map.of();
        }
        try {
            String placeholders = String.join(",", instrumentKeys.stream().map(value -> "?").toList());
            JsonNode theses = execute(
                AI_THESIS_QUERY,
                "SELECT instrument_key, thesis_json FROM equity_ai_theses "
                    + "WHERE instrument_key IN (" + placeholders + ") LIMIT ?",
                withArgs(List.of(), instrumentKeys, List.of(Math.max(1, instrumentKeys.size())))
            );
            Map<String, String> result = new LinkedHashMap<>();
            for (JsonNode thesis : theses) {
                String key = text(thesis, "instrument_key");
                String raw = text(thesis, "thesis_json");
                if (key == null || raw == null) {
                    continue;
                }
                try {
                    JsonNode payload = objectMapper.readTree(raw);
                    String action = payload.path("action").asText(
                        payload.path("stance").asText("")
                    );
                    JsonNode confidence = payload.get("confidence_pct");
                    if (confidence == null) {
                        confidence = payload.get("confidence_score");
                    }
                    action = action.trim().toUpperCase(Locale.ROOT);
                    if (List.of("ADD", "HOLD", "TRIM").contains(action)
                        && confidence != null && confidence.isNumber()) {
                        result.put(key, action + " (" + Math.round(confidence.doubleValue()) + "%)");
                    }
                } catch (Exception ignored) {
                    // Missing or invalid cached AI metadata stays unavailable.
                }
            }
            return result;
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return Map.of();
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                AI_THESIS_QUERY,
                "UNEXPECTED_LOOKUP_ERROR"
            );
            return Map.of();
        }
    }

    private HoldingResearchEnrichment parseRow(
        JsonNode row,
        String aiReview,
        String enrichmentJson,
        String batchId,
        String publishedAt
    ) {
        Integer positive = integer(row, "positive_checks");
        String horizon = normalizeHorizon(text(row, "horizon_tag"));
        Boolean passed = decisionPassed(row);
        Double relativeVolume = doubleValue(featuresValue(row, "rvol_20"));
        String action;
        if (passed == null && positive == null) {
            action = "NOT RATED";
        } else if ("REJECT".equals(horizon)
            || Boolean.FALSE.equals(passed)
            || positive == null
            || positive < 8) {
            action = "TRIM / EXIT";
        } else {
            action = classifyJevSignal(
                positive,
                relativeVolume,
                horizon,
                Boolean.TRUE.equals(passed)
            );
        }
        action = switch (action) {
            case "STRONG BUY" -> "ADD / STRONG BUY";
            case "REJECTED" -> "TRIM / EXIT";
            default -> action;
        };
        String gateReason;
        String decisionGateReason = text(payload(row).path("decision"), "gate_why_reason");
        if (decisionGateReason != null && !decisionGateReason.isBlank()) {
            gateReason = decisionGateReason;
        } else if ("REJECT".equals(horizon)) {
            gateReason = "Horizon REJECT";
        } else if ("TRIM / EXIT".equals(action)) {
            gateReason = positive != null
                ? "Tech " + positive + "/22 • Below minimum"
                : "Jev Gate Rejected";
        } else if ("ADD / STRONG BUY".equals(action) || "BUY".equals(action)) {
            gateReason = "All Gates Passed";
        } else if (positive != null) {
            gateReason = "Tech " + positive + "/22 • Watch";
        } else {
            gateReason = "Research unavailable";
        }
        BigDecimal daily = preferredDecimal(row, "change_pct", "return_1d_pct");
        BigDecimal oneMonth = decimal(row, "return_1m_pct");
        BigDecimal threeMonth = decimal(row, "return_3m_pct");
        return new HoldingResearchEnrichment(
            text(row, "instrument_key"),
            action,
            daily,
            oneMonth,
            threeMonth,
            horizon,
            positive,
            gateReason,
            aiReview == null ? "—" : aiReview,
            booleanValue(row, "is_fno"),
            batchId,
            publishedAt,
            text(row, "updated_at"),
            relativeVolume,
            enrichmentJson,
            "VERIFIED"
        );
    }

    private Boolean decisionPassed(JsonNode row) {
        JsonNode payload = payload(row);
        JsonNode decision = payload.path("decision");
        if (decision.isObject() && decision.has("passed")) {
            if (decision.path("passed").isBoolean()) {
                return decision.path("passed").booleanValue();
            }
        }
        return null;
    }

    private String decisionTier(JsonNode row) {
        JsonNode payload = payload(row);
        JsonNode decision = payload.path("decision");
        String tier = decision.path("signal_tier").asText("");
        if (tier.isBlank()) {
            tier = decision.path("recommendation").asText("");
        }
        return tier.trim().toUpperCase(Locale.ROOT).replace('_', ' ');
    }

    private JsonNode payload(JsonNode row) {
        String raw = text(row, "row_payload_json");
        if (raw == null) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(raw);
        } catch (Exception exception) {
            return objectMapper.createObjectNode();
        }
    }

    private JsonNode featuresValue(JsonNode row, String name) {
        JsonNode payload = payload(row);
        JsonNode features = payload.path("features");
        return features.isObject() ? features.get(name) : null;
    }

    private Double doubleValue(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return Double.valueOf(value.asText());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static String classifyJevSignal(
        int positiveChecks,
        Double relativeVolume,
        String horizon,
        boolean jevPassed
    ) {
        if (!jevPassed
            || "REJECT".equals(horizon)
            || positiveChecks < 8) {
            return "REJECTED";
        }
        if (positiveChecks >= 15
            || (positiveChecks >= 14
                && relativeVolume != null
                && relativeVolume >= 1.2
                && "3–12M • 3Y+".equals(horizon))) {
            return "STRONG BUY";
        }
        if (positiveChecks >= 12) {
            return "BUY";
        }
        return "WATCH";
    }

    private String normalizeHorizon(String raw) {
        if (raw == null || raw.isBlank()) {
            return "—";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "SHORT + LONG" -> "3–12M • 3Y+";
            case "SHORT-TERM", "SHORT_TERM" -> "3–12M";
            case "LONG-TERM", "LONG_TERM" -> "3Y+";
            case "REJECT" -> "REJECT";
            default -> "REJECT";
        };
    }

    private URI tursoEndpoint(String databaseUrl) {
        String url = databaseUrl.trim();
        if (url.startsWith("libsql://")) {
            url = "https://" + url.substring("libsql://".length());
        }
        if (!url.startsWith("https://")) {
            throw new IllegalArgumentException("Turso database URL must use HTTPS");
        }
        URI uri = URI.create(url);
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Turso database URL must not contain query or fragment");
        }
        String path = uri.getPath();
        if (!path.endsWith("/v2/pipeline")) {
            path = path.replaceAll("/+$", "") + "/v2/pipeline";
        }
        return URI.create("https://" + uri.getAuthority() + path);
    }

    private Map<String, Object> hranaValue(Object value) {
        if (value == null) {
            return Map.of("type", "null");
        }
        if (value instanceof Integer || value instanceof Long) {
            return Map.of("type", "integer", "value", value.toString());
        }
        return Map.of("type", "text", "value", value.toString());
    }

    private List<Object> withArgs(List<Object> prefix, List<String> values, List<Object> suffix) {
        List<Object> args = new ArrayList<>(prefix);
        args.addAll(values);
        args.addAll(suffix);
        return args;
    }

    private String firstText(JsonNode rows, String name) {
        if (!rows.isArray() || rows.isEmpty()) {
            return null;
        }
        return text(rows.get(0), name);
    }

    private String text(JsonNode row, String name) {
        JsonNode value = row.get(name);
        return value == null || value.isNull() ? null : value.asText();
    }

    private Integer integer(JsonNode row, String name) {
        JsonNode value = row.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return Integer.valueOf(value.asText());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal decimal(JsonNode row, String name) {
        JsonNode value = row.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        try {
            return new BigDecimal(value.asText()).setScale(8, RoundingMode.HALF_UP);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private BigDecimal preferredDecimal(JsonNode row, String first, String second) {
        BigDecimal value = decimal(row, first);
        if (value == null || value.signum() == 0) {
            BigDecimal fallback = decimal(row, second);
            return fallback != null ? fallback : value;
        }
        return value;
    }

    private Boolean booleanValue(JsonNode row, String name) {
        JsonNode value = row.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return "1".equals(text) || Boolean.parseBoolean(text);
    }

    private static class ArrayNodeBuilder {
        private final com.fasterxml.jackson.databind.node.ArrayNode array;
        ArrayNodeBuilder(ObjectMapper mapper) {
            array = mapper.createArrayNode();
        }
        void add(com.fasterxml.jackson.databind.node.ObjectNode node) {
            array.add(node);
        }
        com.fasterxml.jackson.databind.node.ArrayNode build() {
            return array;
        }
    }
}
