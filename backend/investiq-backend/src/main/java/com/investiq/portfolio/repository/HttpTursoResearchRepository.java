package com.investiq.portfolio.repository;

import com.investiq.equities.service.JevEligibilityPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchDetails;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerListing;
import com.investiq.portfolio.model.PublishedEquityScannerRow;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.portfolio.model.CachedEquityThesis;
import com.investiq.portfolio.service.TursoResearchProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Repository;

@Repository
public class HttpTursoResearchRepository implements TursoResearchRepository {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(HttpTursoResearchRepository.class);
    private static final String ACTIVE_BATCH_QUERY = "active-batch";
    private static final String SCANNER_FEATURES_QUERY = "scanner-features";
    private static final String STAGE0_MARKET_CONTEXT_QUERY = "stage0-market-context";
    private static final String STOCK_ENRICHMENT_QUERY = "stock-enrichment";
    private static final String AI_THESIS_QUERY = "ai-thesis";
    private static final String SCANNER_UNIVERSE_KEY = "ALL_NSE_BSE";
    private static final int SCANNER_PAGE_SIZE = 1_000;
    private static final int SCANNER_KEY_BATCH_SIZE = 400;
    private static final int MAX_SCANNER_ROWS = 10_000;
    private static final int MAX_LOCAL_READ_CACHE_ENTRIES = 256;
    private static final long MAX_LOCAL_READ_CACHE_BYTES = 16L * 1024 * 1024;
    private static final long STAGE3_CACHE_TTL_SECONDS = 7 * 24 * 60 * 60;
    private static final long RATE_LIMIT_CACHE_MIN_SECONDS = 30;

    private record CachedRead(JsonNode result, long sizeBytes) { }

    private record ScannerHistory(
        BigDecimal latestClose,
        BigDecimal previousClose,
        BigDecimal oneMonthBaseClose,
        BigDecimal threeMonthBaseClose,
        int validBars
    ) { }

    private record Stage0MacroSnapshot(Map<String, Object> values, Object fetchedAt) {
        private static Stage0MacroSnapshot empty() {
            return new Stage0MacroSnapshot(Map.of(), null);
        }
    }

    private record CachedStockEnrichment(
        String rawJson,
        Map<String, Object> value,
        double fetchedAt
    ) { }

    private record StockEnrichmentLookup(
        Map<String, CachedStockEnrichment> byInstrument,
        Map<String, String> statusByInstrument,
        boolean complete
    ) { }

    private final TursoResearchProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final boolean localReadCacheEnabled;
    private final Map<String, CachedRead> localReadCache = new HashMap<>();
    private final Map<String, CompletableFuture<JsonNode>> inFlightReadQueries =
        new ConcurrentHashMap<>();
    private long localReadCacheBytes;

    @Autowired
    public HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper,
        Environment environment
    ) {
        this(
            properties,
            objectMapper,
            newHttpClient(),
            environment
        );
    }

    public HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper
    ) {
        this(properties, objectMapper, newHttpClient(), false);
    }

    HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper,
        HttpClient httpClient
    ) {
        this(properties, objectMapper, httpClient, false);
    }

    HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper,
        HttpClient httpClient,
        Environment environment
    ) {
        this(
            properties,
            objectMapper,
            httpClient,
            environment.acceptsProfiles(Profiles.of("local"))
        );
    }

    HttpTursoResearchRepository(
        TursoResearchProperties properties,
        ObjectMapper objectMapper,
        HttpClient httpClient,
        boolean localReadCacheEnabled
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.localReadCacheEnabled = localReadCacheEnabled;
    }

    private static HttpClient newHttpClient() {
        return HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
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
            JsonNode meta = executeRead(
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
            JsonNode rows = executeRead(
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

    @Override
    public PublishedEquityScannerCatalog findPublishedEquityScannerCatalog() {
        String configurationFailure = missingConfigurationCode();
        if (configurationFailure != null) {
            logFailure("MISSING_CONFIGURATION", null, ACTIVE_BATCH_QUERY, configurationFailure);
            return PublishedEquityScannerCatalog.unavailable(
                "The published equity scanner source is not configured."
            );
        }
        try {
            JsonNode metadata = activeScannerMetadata();
            if (metadata == null) {
                return PublishedEquityScannerCatalog.noSnapshot();
            }
            String batchId = text(metadata, "active_batch_id");
            if (batchId == null || batchId.isBlank()) {
                return PublishedEquityScannerCatalog.noSnapshot();
            }
            Integer expectedCount = integer(metadata, "total_symbols");
            if (expectedCount != null && expectedCount > MAX_SCANNER_ROWS) {
                return PublishedEquityScannerCatalog.unavailable(
                    "The published scanner universe exceeds the supported size."
                );
            }

            List<PublishedEquityScannerListing> listings = new ArrayList<>();
            int offset = 0;
            while (offset < MAX_SCANNER_ROWS
                && (expectedCount == null || offset < expectedCount)) {
                JsonNode rows = executeRead(
                    SCANNER_FEATURES_QUERY,
                    "SELECT instrument_key, ticker, exchange, sector, is_fno "
                        + "FROM equity_scanner_features WHERE batch_id = ? "
                        + "AND universe_key = ? ORDER BY instrument_key LIMIT ? OFFSET ?",
                    List.of(batchId, SCANNER_UNIVERSE_KEY, SCANNER_PAGE_SIZE, offset)
                );
                for (JsonNode row : rows) {
                    String instrumentKey = text(row, "instrument_key");
                    String ticker = text(row, "ticker");
                    if (instrumentKey == null || instrumentKey.isBlank()
                        || ticker == null || ticker.isBlank()) {
                        continue;
                    }
                    listings.add(new PublishedEquityScannerListing(
                        ticker,
                        normalizeKey(instrumentKey),
                        text(row, "exchange"),
                        text(row, "sector"),
                        booleanValue(row, "is_fno")
                    ));
                }
                int count = rows.size();
                offset += count;
                if (count < SCANNER_PAGE_SIZE) {
                    break;
                }
            }
            if (offset >= MAX_SCANNER_ROWS
                && (expectedCount == null || expectedCount > MAX_SCANNER_ROWS)) {
                return PublishedEquityScannerCatalog.unavailable(
                    "The published scanner universe exceeds the supported size."
                );
            }
            String status = expectedCount != null && listings.size() < expectedCount
                ? "PARTIAL"
                : "AVAILABLE";
            String message = "PARTIAL".equals(status)
                ? "The published scanner catalog is incomplete."
                : null;
            return new PublishedEquityScannerCatalog(
                status,
                batchId,
                text(metadata, "published_at_ist"),
                expectedCount == null ? listings.size() : expectedCount,
                objectMap(parseObject(text(metadata, "stats_json"))),
                List.copyOf(listings),
                message
            );
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return PublishedEquityScannerCatalog.unavailable(
                "The published scanner catalog could not be loaded."
            );
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                SCANNER_FEATURES_QUERY,
                "UNEXPECTED_SCANNER_CATALOG_ERROR"
            );
            return PublishedEquityScannerCatalog.unavailable(
                "The published scanner catalog could not be loaded."
            );
        }
    }

    @Override
    public PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys
    ) {
        return findPublishedEquityScannerRows(instrumentKeys, null);
    }

    @Override
    public PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint
    ) {
        return findPublishedEquityScannerRows(
            instrumentKeys,
            activeAccessTokenFingerprint,
            JevEligibilityPolicy.Settings.defaults()
        );
    }

    @Override
    public PublishedEquityScannerRows findPublishedEquityScannerRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint,
        JevEligibilityPolicy.Settings jevSettings
    ) {
        JevEligibilityPolicy.Settings configuredSettings = jevSettings == null
            ? JevEligibilityPolicy.Settings.defaults()
            : jevSettings;
        if (instrumentKeys == null || instrumentKeys.isEmpty()) {
            return PublishedEquityScannerRows.unavailable(
                "Select at least one listing before loading scanner data."
            );
        }
        List<String> normalizedKeys = instrumentKeys.stream()
            .filter(value -> value != null && !value.isBlank())
            .map(this::normalizeKey)
            .distinct()
            .limit(MAX_SCANNER_ROWS + 1L)
            .toList();
        if (normalizedKeys.isEmpty()) {
            return PublishedEquityScannerRows.unavailable(
                "Select at least one valid listing before loading scanner data."
            );
        }
        if (normalizedKeys.size() > MAX_SCANNER_ROWS) {
            return PublishedEquityScannerRows.unavailable(
                "The selected scanner universe exceeds the supported size."
            );
        }
        String configurationFailure = missingConfigurationCode();
        if (configurationFailure != null) {
            logFailure("MISSING_CONFIGURATION", null, ACTIVE_BATCH_QUERY, configurationFailure);
            return PublishedEquityScannerRows.unavailable(
                "The published equity scanner source is not configured."
            );
        }
        try {
            JsonNode metadata = activeScannerMetadata();
            if (metadata == null || text(metadata, "active_batch_id") == null) {
                return PublishedEquityScannerRows.noSnapshot();
            }
            String batchId = text(metadata, "active_batch_id");
            List<JsonNode> sourceRows = new ArrayList<>();
            for (int start = 0; start < normalizedKeys.size(); start += SCANNER_KEY_BATCH_SIZE) {
                List<String> batch = normalizedKeys.subList(
                    start,
                    Math.min(start + SCANNER_KEY_BATCH_SIZE, normalizedKeys.size())
                );
                String placeholders = String.join(
                    ",",
                    batch.stream().map(value -> "?").toList()
                );
                JsonNode result = executeRead(
                    SCANNER_FEATURES_QUERY,
                    "SELECT instrument_key, ticker, exchange, sector, is_fno, "
                        + "ltp, change_pct, spread_pct, volume, turnover_20d, "
                        + "adx_14, choppiness_14, piotroski_f, altman_z, "
                        + "promoter_pledge_pct, positive_checks, horizon_tag, "
                        + "return_1d_pct, return_1m_pct, return_3m_pct, is_locked, "
                        + "row_payload_json, updated_at FROM equity_scanner_features "
                        + "WHERE batch_id = ? AND universe_key = ? "
                        + "AND instrument_key IN (" + placeholders + ") LIMIT ?",
                    withArgs(
                        List.of(batchId, SCANNER_UNIVERSE_KEY),
                        batch,
                        List.of(batch.size())
                    )
                );
                for (JsonNode row : result) {
                    if (text(row, "ticker") != null && text(row, "instrument_key") != null) {
                        sourceRows.add(row);
                    }
                }
            }
            Stage0MacroSnapshot stage0Macro = Stage0MacroSnapshot.empty();
            if (sourceRows.stream().anyMatch(this::needsStage0Macro)) {
                try {
                    stage0Macro = findStage0MacroSnapshot();
                } catch (TursoQueryFailure exception) {
                    logFailure(
                        exception.category(),
                        exception.httpStatus(),
                        exception.queryId(),
                        exception.errorCode()
                    );
                }
            }
            List<String> historyKeys = sourceRows.stream()
                .filter(this::needsScannerHistory)
                .map(row -> normalizeKey(text(row, "instrument_key")))
                .distinct()
                .toList();
            Map<String, ScannerHistory> history = Map.of();
            boolean historyUnavailable = false;
            if (!historyKeys.isEmpty()) {
                try {
                    history = findScannerHistory(historyKeys);
                } catch (TursoQueryFailure exception) {
                    logFailure(
                        exception.category(),
                        exception.httpStatus(),
                        exception.queryId(),
                        exception.errorCode()
                    );
                    historyUnavailable = true;
                }
            }
            Map<String, ScannerHistory> loadedHistory = history;
            Stage0MacroSnapshot loadedStage0Macro = stage0Macro;
            Map<String, JevEligibilityPolicy.Input> jevInputs = new LinkedHashMap<>();
            for (JsonNode row : sourceRows) {
                jevInputs.put(
                    normalizeKey(text(row, "instrument_key")),
                    publishedJevInput(row, configuredSettings)
                );
            }
            boolean spreadGateSkipped =
                JevEligibilityPolicy.shouldSkipSpreadGate(jevInputs.values());
            Map<String, JevEligibilityPolicy.Evaluation> jevEvaluations = new LinkedHashMap<>();
            jevInputs.forEach((key, input) ->
                jevEvaluations.put(
                    key,
                    JevEligibilityPolicy.evaluate(input, spreadGateSkipped, configuredSettings)
                )
            );
            ArrayNode stage3Candidates = objectMapper.createArrayNode();
            java.util.Set<String> stage3EligibleKeys = new java.util.LinkedHashSet<>();
            for (JsonNode row : sourceRows) {
                String key = normalizeKey(text(row, "instrument_key"));
                JevEligibilityPolicy.Evaluation evaluation = jevEvaluations.get(key);
                if (evaluation != null
                    && evaluation.passed()
                    && hasPublishedTechnicalFeatures(row)) {
                    stage3Candidates.add(row);
                    stage3EligibleKeys.add(key);
                }
            }
            StockEnrichmentLookup stage3Lookup = loadStockEnrichmentLookup(
                stage3Candidates,
                activeAccessTokenFingerprint
            );
            List<PublishedEquityScannerRow> rows = sourceRows.stream()
                .map(row -> {
                    String key = normalizeKey(text(row, "instrument_key"));
                    return parsePublishedScannerRow(
                        row,
                        loadedHistory.get(key),
                        loadedStage0Macro,
                        jevInputs.get(key),
                        jevEvaluations.get(key),
                        stage3Lookup.byInstrument().get(key),
                        stage3EligibleKeys.contains(key),
                        stage3Lookup.statusByInstrument().get(key)
                    );
                })
                .filter(java.util.Objects::nonNull)
                .toList();
            boolean missingRows = rows.size() != normalizedKeys.size();
            boolean missingMarketContext = rows.stream()
                .anyMatch(row -> row.macro().isEmpty());
            boolean stage3LookupUnavailable = !stage3Lookup.complete();
            String status = missingRows || historyUnavailable || missingMarketContext
                || stage3LookupUnavailable
                ? "PARTIAL"
                : "AVAILABLE";
            List<String> messages = new ArrayList<>();
            if (missingRows) {
                messages.add(
                    "Some selected listings have no record in the active scanner snapshot."
                );
            }
            if (historyUnavailable) {
                messages.add(
                    "Historical return data could not be loaded; published values are shown where available."
                );
            }
            if (missingMarketContext) {
                messages.add(
                    "Cached Stage 0 market context is unavailable for some selected listings."
                );
            }
            if (stage3LookupUnavailable) {
                messages.add(
                    "Stage 3 cache lookup was incomplete; published scanner data remains available."
                );
            } else if (!stage3EligibleKeys.isEmpty()
                && stage3Lookup.byInstrument().size() < stage3EligibleKeys.size()) {
                messages.add(
                    "Cached Stage 3 enrichment is available for "
                        + stage3Lookup.byInstrument().size() + " of "
                        + stage3EligibleKeys.size()
                        + " eligible rows; the remaining rows have no cached record."
                );
            }
            return new PublishedEquityScannerRows(
                status,
                batchId,
                rows,
                messages.isEmpty() ? null : String.join(" ", messages)
            );
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return PublishedEquityScannerRows.unavailable(
                "Published scanner rows could not be loaded."
            );
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                SCANNER_FEATURES_QUERY,
                "UNEXPECTED_SCANNER_ROWS_ERROR"
            );
            return PublishedEquityScannerRows.unavailable(
                "Published scanner rows could not be loaded."
            );
        }
    }

    @Override
    public Optional<CachedEquityThesis> findCachedEquityThesis(String thesisKey) {
        if (thesisKey == null || thesisKey.isBlank() || missingConfigurationCode() != null) {
            return Optional.empty();
        }
        try {
            JsonNode rows = execute(
                AI_THESIS_QUERY,
                "SELECT thesis_json, created_at FROM equity_ai_theses "
                    + "WHERE thesis_key = ? LIMIT 1",
                List.of(thesisKey)
            );
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            JsonNode row = rows.get(0);
            double createdAt;
            try {
                createdAt = Double.parseDouble(text(row, "created_at"));
            } catch (NumberFormatException | NullPointerException exception) {
                return Optional.empty();
            }
            if (!Double.isFinite(createdAt)) {
                return Optional.empty();
            }
            JsonNode thesis = objectMapper.readTree(text(row, "thesis_json"));
            return thesis == null || !thesis.isObject()
                ? Optional.empty()
                : Optional.of(new CachedEquityThesis(
                    thesis,
                    (long) createdAt
                ));
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return Optional.empty();
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                AI_THESIS_QUERY,
                "INVALID_CACHED_EQUITY_THESIS"
            );
            return Optional.empty();
        }
    }

    @Override
    public boolean saveCachedEquityThesis(
        String thesisKey,
        String instrumentKey,
        String thesisJson,
        long createdAtEpochSeconds
    ) {
        if (thesisKey == null || thesisKey.isBlank()
            || instrumentKey == null || instrumentKey.isBlank()
            || thesisJson == null || thesisJson.isBlank()
            || missingConfigurationCode() != null) {
            return false;
        }
        try {
            execute(
                AI_THESIS_QUERY,
                "INSERT INTO equity_ai_theses("
                    + "thesis_key, instrument_key, thesis_json, created_at"
                    + ") VALUES(?, ?, ?, ?) ON CONFLICT(thesis_key) DO UPDATE SET "
                    + "instrument_key = excluded.instrument_key, "
                    + "thesis_json = excluded.thesis_json, "
                    + "created_at = excluded.created_at",
                List.of(thesisKey, normalizeKey(instrumentKey), thesisJson, createdAtEpochSeconds)
            );
            return true;
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return false;
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                AI_THESIS_QUERY,
                "EQUITY_THESIS_CACHE_WRITE_FAILED"
            );
            return false;
        }
    }

    @Override
    public Boolean tryAcquireEquityThesisLease(
        String leaseKey,
        String owner,
        long nowEpochSeconds,
        long expiresAtEpochSeconds
    ) {
        if (leaseKey == null || leaseKey.isBlank()
            || owner == null || owner.isBlank()
            || missingConfigurationCode() != null) {
            return null;
        }
        try {
            JsonNode acquired = execute(
                AI_THESIS_QUERY,
                "INSERT INTO equity_pipeline_leases(lease_key, owner, expires_at) "
                    + "VALUES(?, ?, ?) ON CONFLICT(lease_key) DO UPDATE SET "
                    + "owner = excluded.owner, expires_at = excluded.expires_at "
                    + "WHERE julianday(equity_pipeline_leases.expires_at) "
                    + "<= julianday(?, 'unixepoch') RETURNING lease_key",
                List.of(
                    leaseKey,
                    owner,
                    leaseTimestamp(expiresAtEpochSeconds),
                    nowEpochSeconds
                )
            );
            return !acquired.isEmpty();
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
            return null;
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                AI_THESIS_QUERY,
                "EQUITY_THESIS_LEASE_ACQUIRE_FAILED"
            );
            return null;
        }
    }

    @Override
    public void releaseEquityThesisLease(String leaseKey, String owner) {
        if (leaseKey == null || leaseKey.isBlank()
            || owner == null || owner.isBlank()
            || missingConfigurationCode() != null) {
            return;
        }
        try {
            execute(
                AI_THESIS_QUERY,
                "DELETE FROM equity_pipeline_leases WHERE lease_key = ? AND owner = ?",
                List.of(leaseKey, owner)
            );
        } catch (TursoQueryFailure exception) {
            logFailure(
                exception.category(),
                exception.httpStatus(),
                exception.queryId(),
                exception.errorCode()
            );
        } catch (Exception exception) {
            logFailure(
                "INTERNAL_FAILURE",
                null,
                AI_THESIS_QUERY,
                "EQUITY_THESIS_LEASE_RELEASE_FAILED"
            );
        }
    }

    private String leaseTimestamp(long epochSeconds) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            Instant.ofEpochSecond(epochSeconds).atOffset(ZoneOffset.ofHoursMinutes(5, 30))
        );
    }

    private JsonNode activeScannerMetadata() throws TursoQueryFailure {
        JsonNode rows = executeRead(
            ACTIVE_BATCH_QUERY,
            "SELECT active_batch_id, published_at_ist, total_symbols, stats_json "
                + "FROM equity_scanner_meta WHERE universe_key = ? LIMIT 1",
            List.of(SCANNER_UNIVERSE_KEY)
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Stage0MacroSnapshot findStage0MacroSnapshot() throws TursoQueryFailure {
        JsonNode rows = executeRead(
            STAGE0_MARKET_CONTEXT_QUERY,
            "SELECT universe_snapshot_json FROM equity_universe "
                + "WHERE selection_key = ? LIMIT 1",
            List.of("bootstrap:market_data")
        );
        if (rows.isEmpty()) {
            return Stage0MacroSnapshot.empty();
        }
        JsonNode snapshot = parseObject(text(rows.get(0), "universe_snapshot_json"));
        JsonNode macro = snapshot.path("macro");
        Object fetchedAt = snapshot.hasNonNull("macro_updated_at")
            ? objectMapper.convertValue(snapshot.get("macro_updated_at"), Object.class)
            : null;
        return new Stage0MacroSnapshot(objectMap(macro), fetchedAt);
    }

    private Map<String, ScannerHistory> findScannerHistory(List<String> instrumentKeys)
        throws TursoQueryFailure {
        Map<String, ScannerHistory> history = new LinkedHashMap<>();
        for (int start = 0; start < instrumentKeys.size(); start += SCANNER_KEY_BATCH_SIZE) {
            List<String> batch = instrumentKeys.subList(
                start,
                Math.min(start + SCANNER_KEY_BATCH_SIZE, instrumentKeys.size())
            );
            String placeholders = String.join(
                ",",
                batch.stream().map(value -> "?").toList()
            );
            String sql =
                "WITH candles AS ("
                    + "SELECT history.instrument_key, CAST(candle.key AS INTEGER) AS candle_index, "
                    + "CAST(json_extract(candle.value, '$.close') AS REAL) AS close_price "
                    + "FROM daily_equity_history history "
                    + "JOIN json_each(history.candles_json) candle "
                    + "WHERE history.instrument_key IN (" + placeholders + ") "
                    + "AND json_extract(candle.value, '$.close') IS NOT NULL "
                    + "AND CAST(json_extract(candle.value, '$.close') AS REAL) > 0 "
                    + "AND CAST(json_extract(candle.value, '$.close') AS REAL) < 1.0e308"
                    + "), ranked AS ("
                    + "SELECT instrument_key, close_price, "
                    + "ROW_NUMBER() OVER (PARTITION BY instrument_key "
                    + "ORDER BY candle_index DESC) AS position_from_latest "
                    + "FROM candles"
                    + ") "
                    + "SELECT instrument_key, "
                    + "MAX(CASE WHEN position_from_latest = 1 THEN close_price END) "
                    + "AS latest_close, "
                    + "MAX(CASE WHEN position_from_latest = 2 THEN close_price END) "
                    + "AS previous_close, "
                    + "MAX(CASE WHEN position_from_latest = 22 THEN close_price END) "
                    + "AS one_month_base_close, "
                    + "MAX(CASE WHEN position_from_latest = 64 THEN close_price END) "
                    + "AS three_month_base_close, COUNT(*) AS valid_bars "
                    + "FROM ranked GROUP BY instrument_key LIMIT ?";
            JsonNode result = executeRead(
                "scanner-history",
                sql,
                withArgs(List.of(), batch, List.of(batch.size()))
            );
            for (JsonNode row : result) {
                String instrumentKey = text(row, "instrument_key");
                if (instrumentKey != null) {
                    history.put(
                        normalizeKey(instrumentKey),
                        new ScannerHistory(
                            decimal(row, "latest_close"),
                            decimal(row, "previous_close"),
                            decimal(row, "one_month_base_close"),
                            decimal(row, "three_month_base_close"),
                            integer(row, "valid_bars") == null
                                ? 0
                                : integer(row, "valid_bars")
                        )
                    );
                }
            }
        }
        return history;
    }

    private boolean needsScannerHistory(JsonNode row) {
        JsonNode payload = payload(row);
        JsonNode quote = payload.path("quote");
        JsonNode features = payload.path("features");
        JsonNode scannerFields = payload.path("scanner_fields");
        BigDecimal change = decimal(row, "change_pct");
        if (change == null) {
            change = decimal(quote, "change_pct");
        }
        return change == null
            || change.signum() == 0
            || hasNoNonZeroReturn(row, payload, features, scannerFields, "return_1d_pct")
            || hasNoNonZeroReturn(row, payload, features, scannerFields, "return_1m_pct")
            || hasNoNonZeroReturn(row, payload, features, scannerFields, "return_3m_pct");
    }

    private boolean hasNoNonZeroReturn(
        JsonNode row,
        JsonNode payload,
        JsonNode features,
        JsonNode scannerFields,
        String field
    ) {
        BigDecimal value = cachedScannerReturn(row, payload, features, scannerFields, field);
        return value == null || value.signum() == 0;
    }

    private JevEligibilityPolicy.Input publishedJevInput(
        JsonNode row,
        JevEligibilityPolicy.Settings settings
    ) {
        JsonNode payload = payload(row);
        JsonNode scannerFields = payload.path("scanner_fields");
        JsonNode quote = payload.path("quote");
        JsonNode features = payload.path("features");
        JsonNode fundamentals = payload.path("fundamentals");
        JsonNode decision = payload.path("decision");
        JsonNode classification = decision.path("investment_classification");
        Map<String, Object> featureValues = objectMap(features);
        String horizonTag = scannerText(scannerFields, "horizon_tag", row);
        if (horizonTag == null || horizonTag.isBlank()) {
            horizonTag = scannerText(scannerFields, "investment_tag", row);
        }
        if (horizonTag == null || horizonTag.isBlank()) {
            horizonTag = text(classification, "investment_tag");
        }
        if (horizonTag == null || horizonTag.isBlank()) {
            horizonTag = text(decision, "investment_tag");
        }
        if (horizonTag == null || horizonTag.isBlank()) {
            horizonTag = "REJECT";
        }
        Integer historyBars;
        if (scannerFields.isObject() && scannerFields.has("history_bars")) {
            historyBars = integer(scannerFields, "history_bars");
        } else if (row.has("history_bars")) {
            historyBars = integer(row, "history_bars");
        } else {
            historyBars = featureValues.isEmpty() ? 0 : settings.minHistoryBars();
        }
        JsonNode locked = scannerFields.isObject() && scannerFields.has("is_locked")
            ? scannerFields.get("is_locked")
            : row.has("is_locked")
                ? row.get("is_locked")
                : quote.get("is_circuit_locked");
        return new JevEligibilityPolicy.Input(
            scannerNumber(scannerFields, "ltp", row, quote, "last_price"),
            scannerNumber(scannerFields, "spread_pct", row, quote, "bid_ask_spread_pct"),
            scannerNumber(scannerFields, "volume", row, quote, "volume"),
            scannerNumber(scannerFields, "adx_14", row, features, "adx_14"),
            scannerNumber(
                scannerFields,
                "choppiness_14",
                row,
                features,
                "choppiness_14"
            ),
            scannerNumber(
                scannerFields,
                "piotroski_f",
                row,
                fundamentals,
                "piotroski_f_score"
            ),
            scannerNumber(scannerFields, "altman_z", row, fundamentals, "altman_z_score"),
            scannerNumber(
                scannerFields,
                "promoter_pledge_pct",
                row,
                fundamentals,
                "promoter_pledge_pct"
            ),
            historyBars,
            horizonTag,
            booleanValue(locked),
            doubleValue(features.get("rvol_20")),
            featureValues,
            stringList(decision.path("failed_short")),
            stringList(decision.path("failed_long"))
        );
    }

    private Double scannerNumber(
        JsonNode scannerFields,
        String field,
        JsonNode row,
        JsonNode fallback,
        String fallbackField
    ) {
        if (scannerFields.isObject() && scannerFields.has(field)) {
            return doubleValue(scannerFields.get(field));
        }
        if (row.has(field)) {
            return doubleValue(row.get(field));
        }
        return doubleValue(fallback.get(fallbackField));
    }

    private String scannerText(JsonNode scannerFields, String field, JsonNode row) {
        if (scannerFields.isObject() && scannerFields.has(field)) {
            return text(scannerFields, field);
        }
        return text(row, field);
    }

    private List<String> stringList(JsonNode values) {
        if (values == null || !values.isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode value : values) {
            if (value.isTextual() && !value.asText().isBlank()) {
                result.add(value.asText());
            }
        }
        return List.copyOf(result);
    }

    private Map<String, Object> evaluatedDecision(
        JsonNode decision,
        JevEligibilityPolicy.Input input,
        JevEligibilityPolicy.Evaluation evaluation
    ) {
        Map<String, Object> result = new LinkedHashMap<>(objectMap(decision));
        result.put("passed", evaluation.passed());
        result.put("score", evaluation.technicalScore());
        result.put("signal_tier", evaluation.signal().replace(' ', '_'));
        result.put("reject_reasons", evaluation.rejectReasons());
        result.put("investment_tag", input.horizonTag());
        Map<String, Object> classification = new LinkedHashMap<>(
            objectMap(decision.path("investment_classification"))
        );
        classification.put("piotroski_f", input.piotroskiF());
        classification.put("altman_z", input.altmanZ());
        classification.put("promoter_pledge_pct", input.promoterPledgePct());
        classification.put("investment_tag", input.horizonTag());
        result.put("investment_classification", classification);
        return result;
    }

    private PublishedEquityScannerRow parsePublishedScannerRow(
        JsonNode row,
        ScannerHistory history,
        Stage0MacroSnapshot stage0Macro,
        JevEligibilityPolicy.Input jevInput,
        JevEligibilityPolicy.Evaluation jevEvaluation,
        CachedStockEnrichment cachedEnrichment,
        boolean stage3Eligible,
        String stage3LookupStatus
    ) {
        String ticker = text(row, "ticker");
        String instrumentKey = text(row, "instrument_key");
        if (ticker == null || instrumentKey == null) {
            return null;
        }
        JsonNode payload = payload(row);
        JsonNode features = payload.path("features");
        JsonNode scannerFields = payload.path("scanner_fields");
        JsonNode decision = payload.path("decision");
        JsonNode quote = payload.path("quote");
        JsonNode fundamentals = payload.path("fundamentals");
        Map<String, Object> enrichment = new LinkedHashMap<>(
            objectMap(payload.path("enrichment"))
        );
        if (cachedEnrichment != null) {
            enrichment.putAll(cachedEnrichment.value());
            enrichment.put(
                "cache_lookup_status",
                Boolean.TRUE.equals(cachedEnrichment.value().get("cache_fresh"))
                    ? "FOUND"
                    : "STALE"
            );
        } else if (stage3Eligible) {
            enrichment.put("cache_lookup_status", stage3LookupStatus);
        }
        Integer positiveChecks = jevEvaluation.positiveChecks();
        Double relativeVolume = jevInput.relativeVolume();
        String horizon = normalizeHorizon(jevInput.horizonTag());
        String recommendation = jevEvaluation.signal();
        Double fundScore = jevInput.piotroskiF();
        Double altmanScore = jevInput.altmanZ();
        String fundGrade = JevEligibilityPolicy.fundamentalGradeLabel(
            fundScore,
            altmanScore
        );
        Integer signalScore = jevEvaluation.technicalScore();
        JsonNode historyBars = payload.get("history_bars");
        Integer parsedHistoryBars = historyBars == null || !historyBars.isNumber()
            ? null
            : historyBars.intValue();
        Boolean stage2Passed = jevEvaluation.passed();
        BigDecimal dailyChange = scannerDailyChange(
            row, quote, payload, features, scannerFields, history
        );
        BigDecimal oneMonthChange = scannerReturn(
            row, payload, features, scannerFields, history, "return_1m_pct"
        );
        BigDecimal threeMonthChange = scannerReturn(
            row, payload, features, scannerFields, history, "return_3m_pct"
        );
        String gateReason = jevEvaluation.gateReason();
        Map<String, Object> macro = new LinkedHashMap<>(stage0Macro.values());
        macro.putAll(objectMap(payload.path("macro")));
        Object macroFetchedAt = payload.hasNonNull("macro_fetched_at")
            ? objectMapper.convertValue(payload.get("macro_fetched_at"), Object.class)
            : stage0Macro.fetchedAt();
        return new PublishedEquityScannerRow(
            ticker,
            normalizeKey(instrumentKey),
            text(row, "exchange"),
            text(row, "sector"),
            booleanValue(row, "is_fno"),
            doubleValue(row.get("ltp")),
            dailyChange == null ? null : dailyChange.doubleValue(),
            oneMonthChange == null ? null : oneMonthChange.doubleValue(),
            threeMonthChange == null ? null : threeMonthChange.doubleValue(),
            relativeVolume,
            doubleValue(features.get("rsi_14")),
            positiveChecks,
            signalScore,
            recommendation,
            horizon,
            fundGrade,
            fundScore,
            gateReason,
            stage2Passed,
            booleanValue(row, "is_locked"),
            parsedHistoryBars,
            text(row, "updated_at"),
            objectMap(payload.path("instrument")),
            objectMap(quote),
            objectMap(features),
            objectMap(fundamentals),
            evaluatedDecision(decision, jevInput, jevEvaluation),
            enrichment,
            macro,
            macroFetchedAt
        );
    }

    private boolean needsStage0Macro(JsonNode row) {
        JsonNode payload = payload(row);
        JsonNode macro = payload.path("macro");
        return !macro.isObject()
            || macro.size() == 0
            || !payload.hasNonNull("macro_fetched_at");
    }

    private BigDecimal scannerDailyChange(
        JsonNode row,
        JsonNode quote,
        JsonNode payload,
        JsonNode features,
        JsonNode scannerFields,
        ScannerHistory history
    ) {
        BigDecimal quoteChange = decimal(row, "change_pct");
        if (quoteChange == null) {
            quoteChange = decimal(quote, "change_pct");
        }
        if (quoteChange != null && quoteChange.signum() != 0) {
            return quoteChange;
        }
        if (history != null
            && history.validBars() >= 2
            && history.latestClose() != null
            && history.previousClose() != null
            && history.previousClose().signum() > 0) {
            return percentageChange(history.latestClose(), history.previousClose());
        }
        return cachedScannerReturn(
            row, payload, features, scannerFields, "return_1d_pct"
        );
    }

    private BigDecimal scannerReturn(
        JsonNode row,
        JsonNode payload,
        JsonNode features,
        JsonNode scannerFields,
        ScannerHistory history,
        String field
    ) {
        BigDecimal currentPrice = decimal(payload.path("quote"), "last_price");
        if (currentPrice == null || currentPrice.signum() <= 0) {
            currentPrice = history == null ? null : history.latestClose();
        }
        if (history != null
            && "return_1m_pct".equals(field)
            && history.validBars() >= 22
            && currentPrice != null
            && history.oneMonthBaseClose() != null
            && history.oneMonthBaseClose().signum() > 0) {
            return percentageChange(currentPrice, history.oneMonthBaseClose());
        }
        if (history != null
            && "return_3m_pct".equals(field)
            && history.validBars() >= 64
            && currentPrice != null
            && history.threeMonthBaseClose() != null
            && history.threeMonthBaseClose().signum() > 0) {
            return percentageChange(currentPrice, history.threeMonthBaseClose());
        }
        return cachedScannerReturn(row, payload, features, scannerFields, field);
    }

    private BigDecimal cachedScannerReturn(
        JsonNode row,
        JsonNode payload,
        JsonNode features,
        JsonNode scannerFields,
        String field
    ) {
        BigDecimal firstAvailable = null;
        for (JsonNode source : List.of(row, payload, features, scannerFields)) {
            BigDecimal value = decimal(source, field);
            if (value != null) {
                if (firstAvailable == null) {
                    firstAvailable = value;
                }
                if (value.signum() != 0) {
                    return value;
                }
            }
        }
        return firstAvailable;
    }

    private BigDecimal percentageChange(BigDecimal current, BigDecimal reference) {
        return current.subtract(reference)
            .multiply(BigDecimal.valueOf(100))
            .divide(reference, 8, RoundingMode.HALF_UP);
    }

    private JsonNode parseObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode parsed = objectMapper.readTree(raw);
            return parsed != null && parsed.isObject()
                ? parsed
                : objectMapper.createObjectNode();
        } catch (JsonProcessingException exception) {
            return objectMapper.createObjectNode();
        }
    }

    private Map<String, Object> objectMap(JsonNode value) {
        return value != null && value.isObject()
            ? objectMapper.convertValue(value, new TypeReference<Map<String, Object>>() { })
            : Map.of();
    }

    private String normalizeKey(String key) {
        return key == null
            ? ""
            : key.trim().toUpperCase(Locale.ROOT).replace(':', '|');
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

    JsonNode executeRead(String queryId, String sql, List<Object> args)
        throws TursoQueryFailure {
        if (!localReadCacheEnabled) {
            return executeRemote(queryId, sql, args);
        }
        String cacheKey = readCacheKey(queryId, sql, args);
        if (cacheKey == null) {
            return executeRemote(queryId, sql, args);
        }
        JsonNode cached = cachedRead(cacheKey);
        if (cached != null) {
            return cached;
        }

        CompletableFuture<JsonNode> pending = new CompletableFuture<>();
        CompletableFuture<JsonNode> existing = inFlightReadQueries.putIfAbsent(
            cacheKey,
            pending
        );
        if (existing != null) {
            return awaitRead(existing, queryId);
        }
        try {
            JsonNode cachedAfterElection = cachedRead(cacheKey);
            if (cachedAfterElection != null) {
                pending.complete(cachedAfterElection.deepCopy());
                return cachedAfterElection;
            }
            JsonNode result = executeRemote(queryId, sql, args);
            cacheRead(cacheKey, result);
            pending.complete(result.deepCopy());
            return result;
        } catch (TursoQueryFailure failure) {
            pending.completeExceptionally(failure);
            throw failure;
        } catch (RuntimeException failure) {
            pending.completeExceptionally(failure);
            throw failure;
        } finally {
            inFlightReadQueries.remove(cacheKey, pending);
        }
    }

    public JsonNode executeMigrationStatement(String sql, List<Object> args) {
        if (sql == null || sql.isBlank() || args == null) {
            throw new IllegalArgumentException(
                "A migration statement and arguments are required."
            );
        }
        try {
            return execute("legacy-migration", sql, args);
        } catch (TursoQueryFailure failure) {
            logFailure(
                failure.category,
                failure.httpStatus,
                failure.queryId,
                failure.errorCode
            );
            throw new IllegalStateException(
                "Turso migration statement failed: " + failure.errorCode,
                failure
            );
        }
    }

    public JsonNode executeScheduledJobStatement(String sql, List<Object> args) {
        if (sql == null || sql.isBlank() || args == null) {
            throw new IllegalArgumentException(
                "A scheduled-job statement and arguments are required."
            );
        }
        try {
            return execute("scheduled-market-data-job", sql, args);
        } catch (TursoQueryFailure failure) {
            logFailure(
                failure.category,
                failure.httpStatus,
                failure.queryId,
                failure.errorCode
            );
            throw new IllegalStateException(
                "Turso scheduled-job statement failed: " + failure.errorCode,
                failure
            );
        }
    }

    private String readCacheKey(String queryId, String sql, List<Object> args) {
        try {
            String databaseIdentity = tursoEndpoint(properties.databaseUrl()).toString();
            String identity = objectMapper.writeValueAsString(
                List.of(databaseIdentity, queryId, sql, args)
            );
            return sha256(identity);
        } catch (IllegalArgumentException | JsonProcessingException
            | NoSuchAlgorithmException exception) {
            return null;
        }
    }

    private JsonNode cachedRead(String cacheKey) {
        synchronized (localReadCache) {
            CachedRead cached = localReadCache.get(cacheKey);
            return cached == null ? null : cached.result().deepCopy();
        }
    }

    private void cacheRead(String cacheKey, JsonNode result) {
        long resultSize = result.toString().getBytes(StandardCharsets.UTF_8).length;
        if (resultSize > MAX_LOCAL_READ_CACHE_BYTES) {
            return;
        }
        synchronized (localReadCache) {
            if (localReadCache.containsKey(cacheKey)
                || localReadCache.size() >= MAX_LOCAL_READ_CACHE_ENTRIES
                || localReadCacheBytes + resultSize > MAX_LOCAL_READ_CACHE_BYTES) {
                return;
            }
            localReadCache.put(cacheKey, new CachedRead(result.deepCopy(), resultSize));
            localReadCacheBytes += resultSize;
        }
    }

    private JsonNode awaitRead(
        CompletableFuture<JsonNode> pending,
        String queryId
    ) throws TursoQueryFailure {
        try {
            return pending.get().deepCopy();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TursoQueryFailure(
                "NETWORK_FAILURE", null, queryId, "REQUEST_INTERRUPTED", exception
            );
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof TursoQueryFailure failure) {
                throw failure;
            }
            throw new TursoQueryFailure(
                "INTERNAL_FAILURE", null, queryId, "SHARED_QUERY_FAILED", cause
            );
        }
    }

    private JsonNode execute(String queryId, String sql, List<Object> args)
        throws TursoQueryFailure {
        return executeRemote(queryId, sql, args);
    }

    private JsonNode executeRemote(String queryId, String sql, List<Object> args)
        throws TursoQueryFailure {
        if (properties.readOnly()) {
            TursoReadOnlySqlPolicy.requireAllowed(sql);
        }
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

        HttpResponse<String> response = sendRequest(request, queryId, sql);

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

    private HttpResponse<String> sendRequest(
        HttpRequest request,
        String queryId,
        String sql
    ) throws TursoQueryFailure {
        boolean retryableRead = TursoReadOnlySqlPolicy.allows(sql);
        int attempt = 1;
        while (true) {
            try {
                return httpClient.send(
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
                if (retryableRead && attempt == 1) {
                    LOGGER.warn(
                        "turso_read_retry queryId={} attempt={} errorCode={}",
                        queryId,
                        attempt,
                        errorCode
                    );
                    attempt++;
                    continue;
                }
                throw new TursoQueryFailure(
                    "NETWORK_FAILURE", null, queryId, errorCode, exception
                );
            }
        }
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
        StockEnrichmentLookup lookup = loadStockEnrichmentLookup(rows, false, null);
        Map<String, String> byInstrument = new LinkedHashMap<>();
        lookup.byInstrument().forEach((key, value) -> byInstrument.put(key, value.rawJson()));
        return byInstrument;
    }

    private StockEnrichmentLookup loadStockEnrichmentLookup(JsonNode rows) {
        return loadStockEnrichmentLookup(rows, true, null);
    }

    private StockEnrichmentLookup loadStockEnrichmentLookup(
        JsonNode rows,
        String activeAccessTokenFingerprint
    ) {
        return loadStockEnrichmentLookup(rows, true, activeAccessTokenFingerprint);
    }

    private StockEnrichmentLookup loadStockEnrichmentLookup(
        JsonNode rows,
        boolean publishedRows,
        String activeAccessTokenFingerprint
    ) {
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return new StockEnrichmentLookup(Map.of(), Map.of(), true);
        }
        String analyticsToken = properties.analyticsToken();
        List<String> tokenFingerprints = new ArrayList<>();
        if (activeAccessTokenFingerprint != null
            && !activeAccessTokenFingerprint.isBlank()) {
            tokenFingerprints.add(activeAccessTokenFingerprint);
        }
        if (analyticsToken != null && !analyticsToken.isBlank()) {
            try {
                String fingerprint = sha256(analyticsToken);
                if (!tokenFingerprints.contains(fingerprint)) {
                    tokenFingerprints.add(fingerprint);
                }
            } catch (NoSuchAlgorithmException exception) {
                return unavailableStockEnrichmentLookup(rows, publishedRows);
            }
        }
        if (tokenFingerprints.isEmpty()) {
            return unavailableStockEnrichmentLookup(rows, publishedRows);
        }

        Map<String, List<String>> cacheKeysByInstrument = new LinkedHashMap<>();
        List<String> cacheKeys = new ArrayList<>();
        for (JsonNode row : rows) {
            String instrumentKey = text(row, "instrument_key");
            String ticker = text(row, "ticker");
            if (instrumentKey == null || ticker == null) {
                continue;
            }
            String normalizedInstrumentKey = publishedRows
                ? normalizeKey(instrumentKey)
                : instrumentKey;
            JsonNode instrument = publishedRows
                ? payload(row).path("instrument")
                : objectMapper.createObjectNode();
            String symbol = publishedRows ? text(instrument, "symbol") : ticker;
            if (publishedRows && (symbol == null || symbol.isBlank())) {
                symbol = text(instrument, "trading_symbol");
            }
            if (symbol == null || symbol.isBlank()) {
                symbol = ticker;
            }
            String segment = text(instrument, "segment");
            boolean isBse = publishedRows && ("BSE_EQ".equalsIgnoreCase(segment)
                || normalizedInstrumentKey.startsWith("BSE_EQ|"));
            String exchange = publishedRows
                ? isBse
                    ? "BSE"
                    : Optional.ofNullable(text(row, "exchange")).orElse("NSE")
                : Optional.ofNullable(text(row, "exchange")).orElse("");
            List<String> candidateSymbols = new ArrayList<>();
            candidateSymbols.add(symbol);
            if (publishedRows && isBse) {
                String bareSymbol = symbol.trim().toUpperCase(Locale.ROOT);
                if (bareSymbol.endsWith(".BO")) {
                    bareSymbol = bareSymbol.substring(0, bareSymbol.length() - 3);
                }
                candidateSymbols.add(bareSymbol);
                candidateSymbols.add(bareSymbol + ".BO");
            }
            List<String> instrumentCacheKeys = new ArrayList<>();
            for (String tokenFingerprint : tokenFingerprints) {
                for (String candidateSymbol : candidateSymbols) {
                    String cacheKey = stage3CacheKeyWithFingerprint(
                        normalizedInstrumentKey,
                        candidateSymbol,
                        exchange,
                        tokenFingerprint
                    );
                    if (!cacheKey.isBlank() && !instrumentCacheKeys.contains(cacheKey)) {
                        instrumentCacheKeys.add(cacheKey);
                        if (!cacheKeys.contains(cacheKey)) {
                            cacheKeys.add(cacheKey);
                        }
                    }
                }
            }
            if (!instrumentCacheKeys.isEmpty()) {
                cacheKeysByInstrument.put(normalizedInstrumentKey, instrumentCacheKeys);
            }
        }
        if (cacheKeys.isEmpty()) {
            return unavailableStockEnrichmentLookup(rows, publishedRows);
        }

        Map<String, CachedStockEnrichment> recordsByCacheKey = new LinkedHashMap<>();
        java.util.Set<String> invalidTimestampKeys = new java.util.HashSet<>();
        java.util.Set<String> invalidRecordKeys = new java.util.HashSet<>();
        java.util.Set<String> failedCacheKeys = new java.util.HashSet<>();
        boolean complete = true;
        double now = Instant.now().toEpochMilli() / 1000.0;
        for (int start = 0; start < cacheKeys.size(); start += SCANNER_KEY_BATCH_SIZE) {
            List<String> batch = cacheKeys.subList(
                start,
                Math.min(start + SCANNER_KEY_BATCH_SIZE, cacheKeys.size())
            );
            String placeholders = String.join(",", batch.stream().map(value -> "?").toList());
            try {
                JsonNode records = executeRead(
                    STOCK_ENRICHMENT_QUERY,
                    "SELECT enrichment_key, enrichment_json, fetched_at "
                        + "FROM equity_stock_enrichment "
                        + "WHERE enrichment_key IN (" + placeholders + ") LIMIT ?",
                    withArgs(List.of(), batch, List.of(batch.size()))
                );
                for (JsonNode record : records) {
                    String key = text(record, "enrichment_key");
                    String json = text(record, "enrichment_json");
                    Double fetchedAt = timestampSeconds(record.get("fetched_at"));
                    if (key == null) {
                        continue;
                    }
                    if (!publishedRows) {
                        if (json == null) {
                            continue;
                        }
                        recordsByCacheKey.put(
                            key,
                            new CachedStockEnrichment(json, Map.of(), fetchedAt == null ? 0 : fetchedAt)
                        );
                        continue;
                    }
                    if (fetchedAt == null || fetchedAt > now) {
                        invalidTimestampKeys.add(key);
                        continue;
                    }
                    if (json == null) {
                        invalidRecordKeys.add(key);
                        continue;
                    }
                    JsonNode payload;
                    try {
                        payload = objectMapper.readTree(json);
                    } catch (JsonProcessingException exception) {
                        invalidRecordKeys.add(key);
                        continue;
                    }
                    if (payload == null || !payload.isObject()) {
                        invalidRecordKeys.add(key);
                        continue;
                    }
                    Map<String, Object> values = new LinkedHashMap<>(objectMap(payload));
                    boolean fresh = now - fetchedAt < stockEnrichmentTtlSeconds(payload);
                    values.put("fetched_at", fetchedAt);
                    values.put("cache_source", "TURSO_CACHE");
                    values.put("cache_fresh", fresh);
                    CachedStockEnrichment cached = new CachedStockEnrichment(
                        json,
                        values,
                        fetchedAt
                    );
                    CachedStockEnrichment existing = recordsByCacheKey.get(key);
                    if (existing == null || fetchedAt > existing.fetchedAt()) {
                        recordsByCacheKey.put(key, cached);
                    }
                }
            } catch (TursoQueryFailure exception) {
                complete = false;
                failedCacheKeys.addAll(batch);
                logFailure(
                    exception.category(),
                    exception.httpStatus(),
                    exception.queryId(),
                    exception.errorCode()
                );
            } catch (Exception exception) {
                complete = false;
                failedCacheKeys.addAll(batch);
                logFailure(
                    "INTERNAL_FAILURE",
                    null,
                    STOCK_ENRICHMENT_QUERY,
                    "UNEXPECTED_LOOKUP_ERROR"
                );
            }
        }

        Map<String, CachedStockEnrichment> byInstrument = new LinkedHashMap<>();
        Map<String, String> statusByInstrument = new LinkedHashMap<>();
        cacheKeysByInstrument.forEach((instrumentKey, candidates) -> {
            CachedStockEnrichment latest = null;
            for (String candidate : candidates) {
                CachedStockEnrichment cached = recordsByCacheKey.get(candidate);
                if (cached != null && (latest == null || cached.fetchedAt() > latest.fetchedAt())) {
                    latest = cached;
                }
            }
            if (latest != null) {
                byInstrument.put(instrumentKey, latest);
                statusByInstrument.put(
                    instrumentKey,
                    Boolean.TRUE.equals(latest.value().get("cache_fresh")) ? "FOUND" : "STALE"
                );
            } else if (candidates.stream().anyMatch(failedCacheKeys::contains)) {
                statusByInstrument.put(instrumentKey, "UNAVAILABLE");
            } else if (candidates.stream().anyMatch(invalidTimestampKeys::contains)) {
                statusByInstrument.put(instrumentKey, "INVALID_TIMESTAMP");
            } else if (candidates.stream().anyMatch(invalidRecordKeys::contains)) {
                statusByInstrument.put(instrumentKey, "INVALID_RECORD");
            } else {
                statusByInstrument.put(instrumentKey, "MISSING");
            }
        });
        return new StockEnrichmentLookup(byInstrument, statusByInstrument, complete);
    }

    private StockEnrichmentLookup unavailableStockEnrichmentLookup(
        JsonNode rows,
        boolean publishedRows
    ) {
        Map<String, String> statuses = new LinkedHashMap<>();
        if (publishedRows && rows != null && rows.isArray()) {
            for (JsonNode row : rows) {
                String instrumentKey = text(row, "instrument_key");
                if (instrumentKey != null) {
                    statuses.put(normalizeKey(instrumentKey), "UNAVAILABLE");
                }
            }
        }
        return new StockEnrichmentLookup(Map.of(), statuses, false);
    }

    private boolean hasPublishedTechnicalFeatures(JsonNode row) {
        JsonNode payload = payload(row);
        JsonNode features = payload.path("features");
        JsonNode decisionFeatures = payload.path("decision").path("features");
        return (features.isObject() && !features.isEmpty())
            || (decisionFeatures.isObject() && !decisionFeatures.isEmpty());
    }

    private long stockEnrichmentTtlSeconds(JsonNode payload) {
        JsonNode derivatives = payload.path("derivatives");
        if (!"RATE_LIMITED".equals(text(derivatives, "status"))) {
            return STAGE3_CACHE_TTL_SECONDS;
        }
        Double retryAfter = doubleValue(derivatives.get("retry_after_seconds"));
        long retryTtl = retryAfter == null ? 0 : (long) Math.ceil(retryAfter);
        return Math.max(RATE_LIMIT_CACHE_MIN_SECONDS, retryTtl);
    }

    private Double timestampSeconds(JsonNode value) {
        if (value == null || value.isNull() || value.isBoolean()) {
            return null;
        }
        String timestamp = value.asText().trim();
        if (timestamp.isEmpty()) {
            return null;
        }
        try {
            double numeric = Double.parseDouble(timestamp);
            return Double.isFinite(numeric) ? numeric : null;
        } catch (NumberFormatException exception) {
            String parsedTimestamp = timestamp;
            if (parsedTimestamp.endsWith(" IST")) {
                parsedTimestamp = parsedTimestamp
                    .substring(0, parsedTimestamp.length() - 4)
                    .replace(' ', 'T');
                try {
                    LocalDateTime local = LocalDateTime.parse(
                        parsedTimestamp,
                        DateTimeFormatter.ISO_LOCAL_DATE_TIME
                    );
                    return instantSeconds(local.toInstant(ZoneOffset.ofHoursMinutes(5, 30)));
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
            try {
                return instantSeconds(
                    OffsetDateTime.parse(parsedTimestamp.replace(' ', 'T')).toInstant()
                );
            } catch (RuntimeException ignored) {
                try {
                    String localTimestamp = parsedTimestamp.replace(' ', 'T');
                    LocalDateTime local = LocalDateTime.parse(
                        localTimestamp,
                        DateTimeFormatter.ISO_LOCAL_DATE_TIME
                    );
                    return instantSeconds(local.toInstant(ZoneOffset.ofHoursMinutes(5, 30)));
                } catch (RuntimeException ignoredLocal) {
                    return null;
                }
            }
        }
    }

    private double instantSeconds(Instant instant) {
        return instant.getEpochSecond() + instant.getNano() / 1_000_000_000.0;
    }

    private static String stage3CacheKeyWithFingerprint(
        String instrumentKey,
        String symbol,
        String exchange,
        String tokenFingerprint
    ) {
        try {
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
        String decisionGateReason = text(payload(row).path("decision"), "gate_why_reason");
        String gateReason = portfolioGateReason(
            action,
            horizon,
            decisionGateReason,
            relativeVolume,
            positive,
            integer(row, "piotroski_f")
        );
        JsonNode rowPayload = payload(row);
        JsonNode features = rowPayload.path("features");
        JsonNode scannerFields = rowPayload.path("scanner_fields");
        BigDecimal daily = scannerDailyChange(
            row,
            rowPayload.path("quote"),
            rowPayload,
            features,
            scannerFields,
            null
        );
        BigDecimal oneMonth = scannerReturn(
            row, rowPayload, features, scannerFields, null, "return_1m_pct"
        );
        BigDecimal threeMonth = scannerReturn(
            row, rowPayload, features, scannerFields, null, "return_3m_pct"
        );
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
            "VERIFIED",
            researchDetails(row, enrichmentJson)
        );
    }

    static String portfolioGateReason(
        String action,
        String horizon,
        String decisionGateReason,
        Double relativeVolume,
        Integer positiveChecks,
        Integer piotroskiScore
    ) {
        if ("REJECT".equals(horizon)) {
            return "Horizon REJECT";
        }
        if ("TRIM / EXIT".equals(action)
            && decisionGateReason != null
            && !decisionGateReason.isBlank()) {
            return decisionGateReason;
        }
        if (relativeVolume != null && relativeVolume < 1.0) {
            return "Tech " + (positiveChecks == null ? "—" : positiveChecks)
                + "/22 • Low Rel Vol";
        }
        if (piotroskiScore != null && piotroskiScore <= 3) {
            return "Weak Fund. (F" + piotroskiScore + ")";
        }
        if ("ADD / STRONG BUY".equals(action) || "BUY".equals(action)) {
            return "All Gates Passed";
        }
        if (positiveChecks != null) {
            return "Tech " + positiveChecks + "/22 • Watch";
        }
        return "Research unavailable";
    }

    private HoldingResearchDetails researchDetails(JsonNode row, String enrichmentJson) {
        JsonNode rowPayload = payload(row);
        Map<String, Object> features = rowPayload.path("features").isObject()
            ? objectMap(rowPayload.path("features"))
            : null;
        Map<String, Object> fundamentals = new LinkedHashMap<>();
        for (String field : List.of("piotroski_f", "altman_z", "promoter_pledge_pct")) {
            JsonNode value = row.get(field);
            if (value != null && !value.isNull()) {
                fundamentals.put(field, objectMapper.convertValue(value, Object.class));
            }
        }
        fundamentals.putAll(objectMap(rowPayload.path("fundamentals")));
        Map<String, Object> stage3Enrichment = null;
        if (enrichmentJson != null && !enrichmentJson.isBlank()) {
            try {
                JsonNode stage3 = objectMapper.readTree(enrichmentJson);
                if (stage3 != null && stage3.isObject()) {
                    stage3Enrichment = objectMap(stage3);
                }
            } catch (JsonProcessingException exception) {
                LOGGER.info("turso_research_details category=INVALID_STAGE3_JSON");
            }
        }
        return new HoldingResearchDetails(
            features,
            fundamentals.isEmpty() ? null : fundamentals,
            stage3Enrichment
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
            double parsed = Double.parseDouble(value.asText());
            return Double.isFinite(parsed) ? parsed : null;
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
        return booleanValue(row.get(name));
    }

    private Boolean booleanValue(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isBoolean()) {
            return value.booleanValue();
        }
        if (value.isNumber()) {
            return value.doubleValue() == 1.0;
        }
        String text = value.asText();
        String normalized = text.trim();
        return "1".equals(normalized)
            || "yes".equalsIgnoreCase(normalized)
            || Boolean.parseBoolean(normalized);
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
