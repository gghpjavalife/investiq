package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.service.EquityCandleHistory;
import com.investiq.marketdata.service.LegacyInstrumentIdentityMapping;
import com.investiq.marketdata.service.MarketDataCache;
import com.investiq.marketdata.service.MarketDataCache.Kind;
import com.investiq.marketdata.service.MarketDataPipelineStore;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class TursoEquityPublicationStore implements EquityPublicationStore {
    private static final int WRITE_BATCH_SIZE = 20;
    private static final int COVERAGE_SCAN_PAGE_SIZE = 500;
    private static final Pattern SAFE_JSON_PATH = Pattern.compile("[A-Za-z0-9_]+");
    private static final DateTimeFormatter DATABASE_TIMESTAMP =
        DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'")
            .withZone(ZoneOffset.UTC);

    private final HttpTursoResearchRepository turso;
    private final ObjectMapper objectMapper;
    private final MarketDataCache cache;

    @Autowired
    public TursoEquityPublicationStore(
        HttpTursoResearchRepository turso,
        ObjectMapper objectMapper,
        MarketDataCache cache
    ) {
        this.turso = turso;
        this.objectMapper = objectMapper;
        this.cache = cache;
    }

    public TursoEquityPublicationStore(
        HttpTursoResearchRepository turso,
        ObjectMapper objectMapper
    ) {
        this(
            turso,
            objectMapper,
            new MarketDataCache(Clock.systemUTC(), 256, 16L * 1024 * 1024)
        );
    }

    @Override
    public List<JsonNode> loadInputsAfter(String cursor, int limit) {
        return loadInputsAfter(cursor, limit, "uncached");
    }

    @Override
    public List<JsonNode> loadInputsAfter(
        String cursor,
        int limit,
        String snapshotVersion
    ) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Analysis page size must be between 1 and 100.");
        }
        if (snapshotVersion == null || snapshotVersion.isBlank()) {
            throw new IllegalArgumentException("A publication input version is required.");
        }
        String normalizedCursor = cursor == null ? "" : cursor;
        JsonNode cached = cache.getOrLoad(
            new MarketDataCache.Key(
                Kind.PUBLICATION_INPUTS,
                "NSE_BSE",
                "DERIVED",
                normalizedCursor + ":" + limit,
                snapshotVersion,
                "PUBLIC"
            ),
            Duration.ofSeconds(30),
            () -> loadInputPage(normalizedCursor, limit)
        );
        List<JsonNode> result = new ArrayList<>();
        if (cached.isArray()) {
            cached.forEach(row -> result.add(row.deepCopy()));
        }
        return List.copyOf(result);
    }

    @Override
    public InputCoverage loadInputCoverage() {
        int activeInstrumentCount = 0;
        int verifiedLegacyAliasCount = 0;
        String cursor = "";
        while (true) {
            JsonNode rows = turso.executeScheduledJobStatement(
                "SELECT i.instrument_key, i.identity_source, i.ticker, i.exchange, i.mic, "
                    + "i.trading_symbol, i.isin, i.provider_ids_json, "
                    + "canonical.instrument_key AS canonical_instrument_key, "
                    + "canonical.identity_source AS canonical_identity_source, "
                    + "canonical.ticker AS canonical_ticker, "
                    + "canonical.exchange AS canonical_exchange, "
                    + "canonical.mic AS canonical_mic, "
                    + "canonical.trading_symbol AS canonical_trading_symbol, "
                    + "canonical.isin AS canonical_isin "
                    + "FROM investiq_instruments i "
                    + "LEFT JOIN investiq_instruments canonical "
                    + "ON canonical.instrument_key = "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp') "
                    + "AND canonical.is_active = 1 "
                    + "WHERE i.is_active = 1 AND i.identity_source = 'UPSTOX' "
                    + "AND i.instrument_key LIKE 'NSE_EQ|%' "
                    + "AND i.instrument_key > ? "
                    + "ORDER BY i.instrument_key LIMIT ?",
                List.of(cursor, COVERAGE_SCAN_PAGE_SIZE)
            );
            if (rows == null || !rows.isArray()) {
                throw new IllegalStateException(
                    "Turso returned an invalid publication coverage page."
                );
            }
            if (rows.isEmpty()) {
                break;
            }
            for (JsonNode row : rows) {
                activeInstrumentCount++;
                if (isVerifiedLegacyAlias(row)) {
                    verifiedLegacyAliasCount++;
                }
                cursor = text(row, "instrument_key");
            }
            if (rows.size() < COVERAGE_SCAN_PAGE_SIZE) {
                break;
            }
        }
        return new InputCoverage(activeInstrumentCount, verifiedLegacyAliasCount);
    }

    private JsonNode loadInputPage(String cursor, int limit) {
        String now = Instant.now().toString();
        int scanPageSize = limit;
        String scanCursor = cursor;
        ArrayNode selectedRows = objectMapper.createArrayNode();
        while (selectedRows.size() < limit) {
            JsonNode rows = loadInputScanPage(scanCursor, scanPageSize, now);
            if (rows.isEmpty()) {
                break;
            }
            for (JsonNode row : rows) {
                scanCursor = text(row, "instrument_key");
                if (!isVerifiedLegacyAlias(row)) {
                    mergeReconciledHistory(row);
                    selectedRows.add(row);
                    if (selectedRows.size() == limit) {
                        break;
                    }
                }
            }
            if (rows.size() < scanPageSize) {
                break;
            }
        }
        for (JsonNode row : selectedRows) {
            cacheSourceJson(
                row, "instrument_json", Kind.INSTRUMENTS, "UPSTOX+BSE",
                Duration.ofHours(12)
            );
            cacheSourceJson(
                row, "quote_json", Kind.EQUITY_PRICES, "UPSTOX",
                Duration.ofHours(1)
            );
            cacheSourceJson(
                row, "history_json", Kind.EQUITY_HISTORY, "UPSTOX",
                Duration.ofDays(1)
            );
            cacheSourceJson(
                row, "fundamentals_json", Kind.FUNDAMENTALS, "YAHOO_QUERY",
                Duration.ofDays(7)
            );
            cacheSourceJson(
                row, "yahoo_enrichment_json", Kind.ENRICHMENT, "YAHOO_QUERY",
                expiryTtl(row, "yahoo_enrichment_expires_at")
            );
            cacheSourceJson(
                row, "options_enrichment_json", Kind.ENRICHMENT, "UPSTOX_OPTIONS",
                expiryTtl(row, "options_enrichment_expires_at")
            );
        }
        return selectedRows;
    }

    private JsonNode loadInputScanPage(String cursor, int limit, String now) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT i.instrument_key, i.ticker, i.exchange, i.mic, i.segment, "
                + "i.instrument_type, i.source_payload_json AS instrument_json, "
                + "i.identity_source, i.trading_symbol, i.isin, "
                + "i.provider_ids_json, canonical.instrument_key AS canonical_instrument_key, "
                + "canonical.identity_source AS canonical_identity_source, "
                + "canonical.ticker AS canonical_ticker, "
                + "canonical.exchange AS canonical_exchange, "
                + "canonical.mic AS canonical_mic, "
                + "canonical.trading_symbol AS canonical_trading_symbol, "
                + "canonical.isin AS canonical_isin, "
                + "q.quote_payload_json AS quote_json, h.candles_json AS history_json, "
                + "reconciled.candles_json AS reconciled_history_json, "
                + "(SELECT f.payload_json FROM investiq_equity_fundamentals f "
                + "WHERE f.instrument_key = i.instrument_key AND f.source = 'YAHOO_QUERY' "
                + "ORDER BY f.last_success_at DESC LIMIT 1) AS fundamentals_json, "
                + "(SELECT e.payload_json FROM investiq_equity_enrichment e "
                + "WHERE e.instrument_key = i.instrument_key "
                + "AND e.source = 'YAHOO_QUERY' AND e.expires_at >= ? "
                + "ORDER BY e.fetched_at DESC LIMIT 1) AS yahoo_enrichment_json, "
                + "(SELECT e.expires_at FROM investiq_equity_enrichment e "
                + "WHERE e.instrument_key = i.instrument_key "
                + "AND e.source = 'YAHOO_QUERY' AND e.expires_at >= ? "
                + "ORDER BY e.fetched_at DESC LIMIT 1) AS yahoo_enrichment_expires_at, "
                + "(SELECT e.payload_json FROM investiq_equity_enrichment e "
                + "WHERE e.instrument_key = i.instrument_key "
                + "AND e.source = 'UPSTOX_OPTIONS' AND e.expires_at >= ? "
                + "ORDER BY e.fetched_at DESC LIMIT 1) AS options_enrichment_json, "
                + "(SELECT e.expires_at FROM investiq_equity_enrichment e "
                + "WHERE e.instrument_key = i.instrument_key "
                + "AND e.source = 'UPSTOX_OPTIONS' AND e.expires_at >= ? "
                + "ORDER BY e.fetched_at DESC LIMIT 1) AS options_enrichment_expires_at, "
                + "q.quote_timestamp, q.synced_at AS quote_synced_at "
                + "FROM investiq_instruments i "
                + "LEFT JOIN investiq_instruments canonical "
                + "ON canonical.instrument_key = "
                + "json_extract(i.provider_ids_json, '$.legacy_gghp') "
                + "AND canonical.is_active = 1 "
                + "LEFT JOIN investiq_equity_prices q "
                + "ON q.instrument_key = i.instrument_key AND q.source = 'UPSTOX' "
                + "LEFT JOIN investiq_equity_history h "
                + "ON h.instrument_key = i.instrument_key AND h.source = 'UPSTOX' "
                + "LEFT JOIN investiq_equity_history reconciled "
                + "ON i.identity_source = 'LEGACY_GGHP' "
                + "AND reconciled.instrument_key = i.instrument_key "
                + "AND reconciled.source = 'LEGACY_GGHP_RECONCILED' "
                + "WHERE i.is_active = 1 AND i.identity_source = 'UPSTOX' "
                + "AND i.instrument_key LIKE 'NSE_EQ|%' "
                + "AND i.instrument_key > ? "
                + "ORDER BY i.instrument_key LIMIT ?",
            List.of(now, now, now, now, cursor, limit)
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned an invalid publication input page.");
        }
        return rows;
    }

    private boolean isVerifiedLegacyAlias(JsonNode row) {
        return LegacyInstrumentIdentityMapping.verified(
            objectMapper,
            text(row, "instrument_key"),
            text(row, "identity_source"),
            text(row, "ticker"),
            text(row, "exchange"),
            text(row, "mic"),
            text(row, "trading_symbol"),
            text(row, "isin"),
            text(row, "provider_ids_json"),
            text(row, "canonical_instrument_key"),
            text(row, "canonical_identity_source"),
            text(row, "canonical_ticker"),
            text(row, "canonical_exchange"),
            text(row, "canonical_mic"),
            text(row, "canonical_trading_symbol"),
            text(row, "canonical_isin")
        ).isPresent();
    }

    private void mergeReconciledHistory(JsonNode row) {
        if (!"LEGACY_GGHP".equals(text(row, "identity_source"))) {
            return;
        }
        String canonicalRaw = text(row, "history_json");
        String reconciledRaw = text(row, "reconciled_history_json");
        if (reconciledRaw == null || reconciledRaw.isBlank()) {
            return;
        }
        try {
            JsonNode canonical = canonicalRaw == null
                ? null
                : objectMapper.readTree(canonicalRaw);
            JsonNode reconciled = objectMapper.readTree(reconciledRaw);
            JsonNode merged = EquityCandleHistory.mergeByTradeDate(
                objectMapper,
                reconciled,
                canonical
            );
            ((ObjectNode) row).put("history_json", merged.toString());
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException(
                "Stored equity history contains invalid JSON.",
                exception
            );
        }
    }

    private void cacheSourceJson(
        JsonNode row,
        String field,
        Kind kind,
        String source,
        Duration ttl
    ) {
        String instrumentKey = text(row, "instrument_key");
        String raw = text(row, field);
        if (instrumentKey == null || raw == null || raw.isBlank()
            || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            JsonNode value = objectMapper.readTree(raw);
            if (value == null) {
                return;
            }
            String market = text(row, "mic");
            cache.put(
                new MarketDataCache.Key(
                    kind,
                    market == null ? "UNKNOWN" : market,
                    source,
                    instrumentKey,
                    sha256(raw),
                    "PUBLIC"
                ),
                value,
                ttl
            );
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException(
                "Stored publication source JSON is invalid: " + field,
                exception
            );
        }
    }

    private Duration expiryTtl(JsonNode row, String field) {
        String raw = text(row, field);
        if (raw == null) {
            return Duration.ZERO;
        }
        try {
            Duration remaining = Duration.between(Instant.now(), Instant.parse(raw));
            return remaining.isNegative() || remaining.isZero()
                ? Duration.ZERO
                : remaining.compareTo(Duration.ofDays(7)) > 0
                    ? Duration.ofDays(7)
                    : remaining;
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Stored enrichment expiry is invalid.", exception);
        }
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                digest.digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not hash cached market data.", exception);
        }
    }

    @Override
    public JsonNode loadMarketRegime() {
        return loadMarketRegime("latest");
    }

    @Override
    public JsonNode loadMarketRegime(String version) {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("A market-context version is required.");
        }
        return cache.getOrLoad(
            new MarketDataCache.Key(
                Kind.MARKET_CONTEXT,
                "GLOBAL",
                "YAHOO_FINANCE",
                "^NSEI",
                version,
                "PUBLIC"
            ),
            Duration.ofDays(5),
            this::loadMarketRegimeFromStore
        );
    }

    private JsonNode loadMarketRegimeFromStore() {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT payload_json FROM investiq_market_context "
                + "WHERE source = 'YAHOO_FINANCE' AND context_key = '^NSEI' LIMIT 1",
            List.of()
        );
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return objectMapper.createObjectNode();
        }
        String payload = text(rows.get(0), "payload_json");
        if (payload == null || payload.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(payload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException(
                "Stored market-regime context is invalid JSON.",
                exception
            );
        }
    }

    @Override
    public String activeContentHash(String universeKey) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT p.content_hash FROM investiq_equity_publication_pointer a "
                + "JOIN investiq_equity_publications p "
                + "ON p.universe_key = a.universe_key "
                + "AND p.publication_id = a.publication_id "
                + "WHERE a.universe_key = ? AND p.status = 'READY' LIMIT 1",
            List.of(universeKey)
        );
        return rows != null && rows.isArray() && !rows.isEmpty()
            ? text(rows.get(0), "content_hash")
            : null;
    }

    @Override
    public JsonNode loadActivePublication(String universeKey) {
        return firstRow(turso.executeScheduledJobStatement(
            "SELECT p.universe_key, p.publication_id, p.source, p.published_at, "
                + "p.total_symbols, p.stats_json, p.status, p.content_hash, p.source_version "
                + "FROM investiq_equity_publication_pointer a "
                + "JOIN investiq_equity_publications p "
                + "ON p.universe_key = a.universe_key AND p.publication_id = a.publication_id "
                + "WHERE a.universe_key = ? LIMIT 1",
            List.of(universeKey)
        ));
    }

    @Override
    public JsonNode validateActivePublication(String universeKey, String publicationId) {
        String sql = "SELECT p.universe_key, p.publication_id, p.source, p.published_at, "
            + "p.total_symbols, p.stats_json, p.status, p.content_hash, p.source_version, "
            + "(SELECT COUNT(*) FROM investiq_equity_summary s "
            + "WHERE s.universe_key = p.universe_key "
            + "AND s.publication_id = p.publication_id) AS summaries_count, "
            + "(SELECT COUNT(*) FROM investiq_equity_decisions d "
            + "WHERE d.universe_key = p.universe_key "
            + "AND d.publication_id = p.publication_id) AS decisions_count, "
            + "(SELECT COUNT(DISTINCT calculation_version) "
            + "FROM investiq_equity_summary s WHERE s.universe_key = p.universe_key "
            + "AND s.publication_id = p.publication_id) AS calculation_versions, "
            + "(SELECT MIN(calculation_version) FROM investiq_equity_summary s "
            + "WHERE s.universe_key = p.universe_key "
            + "AND s.publication_id = p.publication_id) AS calculation_version, "
            + "(SELECT COUNT(DISTINCT configuration_hash) "
            + "FROM investiq_equity_summary s WHERE s.universe_key = p.universe_key "
            + "AND s.publication_id = p.publication_id) AS configuration_hashes, "
            + "(SELECT MIN(configuration_hash) FROM investiq_equity_summary s "
            + "WHERE s.universe_key = p.universe_key "
            + "AND s.publication_id = p.publication_id) AS configuration_hash, "
            + checkpointProjection("catalog", "UPSTOX+BSE", "INSTRUMENT_CATALOG")
            + ", "
            + checkpointProjection("history", "UPSTOX", "EQUITY_HISTORY")
            + ", "
            + checkpointProjection(
                "history_attestation",
                MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
                "EQUITY_HISTORY"
            )
            + ", "
            + checkpointJsonProjection(
                "history_attestation",
                MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
                "EQUITY_HISTORY"
            )
            + ", "
            + checkpointProjection("quotes", "UPSTOX", "EQUITY_QUOTES")
            + ", "
            + checkpointProjection("fundamentals", "YAHOO_QUERY", "EQUITY_FUNDAMENTALS")
            + ", "
            + checkpointProjection("macro", "YAHOO_FINANCE", "MACRO_CONTEXT")
            + "FROM investiq_equity_publications p "
            + "JOIN investiq_equity_publication_pointer a "
            + "ON a.universe_key = p.universe_key AND a.publication_id = p.publication_id "
            + "WHERE p.universe_key = ? AND p.publication_id = ? LIMIT 1";
        return firstRow(turso.executeScheduledJobStatement(
            sql, List.of(universeKey, publicationId)
        ));
    }

    @Override
    public JsonNode loadPublicationHashes(String universeKey, String publicationId) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT s.instrument_key, s.content_hash AS summary_hash, "
                + "d.content_hash AS decision_hash, "
                + "json_extract(s.input_hashes_json, '$.market_regime') "
                + "AS market_regime_hash "
                + "FROM investiq_equity_summary s "
                + "JOIN investiq_equity_decisions d "
                + "ON d.universe_key = s.universe_key "
                + "AND d.publication_id = s.publication_id "
                + "AND d.instrument_key = s.instrument_key "
                + "AND d.calculation_version = s.calculation_version "
                + "AND d.configuration_hash = s.configuration_hash "
                + "WHERE s.universe_key = ? AND s.publication_id = ? "
                + "AND EXISTS (SELECT 1 FROM investiq_equity_publication_pointer p "
                + "WHERE p.universe_key = s.universe_key "
                + "AND p.publication_id = s.publication_id) "
                + "ORDER BY s.instrument_key LIMIT ?",
            List.of(universeKey, publicationId, 10_000)
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned invalid publication hash rows.");
        }
        return rows;
    }

    private String checkpointProjection(String alias, String source, String dataset) {
        return "(SELECT status FROM investiq_source_sync_state "
            + "WHERE source = '" + source + "' AND dataset = '" + dataset
            + "' LIMIT 1) AS " + alias + "_status, "
            + "(SELECT source_version FROM investiq_source_sync_state "
            + "WHERE source = '" + source + "' AND dataset = '" + dataset
            + "' LIMIT 1) AS " + alias + "_source_version, "
            + "(SELECT last_succeeded_at FROM investiq_source_sync_state "
            + "WHERE source = '" + source + "' AND dataset = '" + dataset
            + "' LIMIT 1) AS " + alias + "_last_succeeded_at ";
    }

    private String checkpointJsonProjection(String alias, String source, String dataset) {
        return "(SELECT checkpoint_json FROM investiq_source_sync_state "
            + "WHERE source = '" + source + "' AND dataset = '" + dataset
            + "' LIMIT 1) AS " + alias + "_checkpoint_json ";
    }

    @Override
    public JsonNode loadSummaryPage(
        String universeKey,
        String publicationId,
        String marketUniverse,
        int limit,
        int offset,
        String sort,
        String direction,
        JsonNode filters
    ) {
        if (limit < 1 || limit > 100 || offset < 0) {
            throw new IllegalArgumentException("Summary pagination is outside supported bounds.");
        }
        String orderExpression = sortExpression(sort);
        String orderDirection = switch (direction == null ? "" : direction.toLowerCase(Locale.ROOT)) {
            case "asc" -> "ASC";
            case "desc" -> "DESC";
            default -> throw new IllegalArgumentException("Summary sort direction is invalid.");
        };
        List<Object> args = new ArrayList<>();
        String where = summaryWhere(
            universeKey, publicationId, marketUniverse, filters, args
        );
        String from = summaryFrom();
        String sql = summarySelect(true)
            + from + where + " ORDER BY " + orderExpression + " IS NULL ASC, "
            + orderExpression + " " + orderDirection
            + ", lower(s.ticker) ASC, s.instrument_key ASC LIMIT ? OFFSET ?";
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(limit);
        pageArgs.add(offset);
        JsonNode rows = turso.executeScheduledJobStatement(sql, pageArgs);
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned an invalid equity summary page.");
        }
        int total = rows.isEmpty()
            ? countSummaryRows(from, where, args)
            : rows.get(0).path("total_matches").asInt(-1);
        if (total < 0) {
            throw new IllegalStateException("Turso returned an invalid equity summary count.");
        }
        ObjectNode result = objectMapper.createObjectNode();
        result.put("total", total);
        result.set("rows", rows);
        return result;
    }

    @Override
    public JsonNode loadSummaryCandidates(
        String universeKey,
        String publicationId,
        String marketUniverse,
        String sort,
        String direction,
        JsonNode filters
    ) {
        String orderExpression = sortExpression(sort);
        String orderDirection = switch (direction == null ? "" : direction.toLowerCase(Locale.ROOT)) {
            case "asc" -> "ASC";
            case "desc" -> "DESC";
            default -> throw new IllegalArgumentException("Summary sort direction is invalid.");
        };
        List<Object> args = new ArrayList<>();
        String where = summaryWhere(
            universeKey, publicationId, marketUniverse, filters, args
        );
        JsonNode rows = turso.executeScheduledJobStatement(
            summarySelect(false) + summaryFrom() + where
                + " ORDER BY " + orderExpression + " IS NULL ASC, "
                + orderExpression + " " + orderDirection
                + ", lower(s.ticker) ASC, s.instrument_key ASC",
            args
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned invalid equity summary candidates.");
        }
        return rows;
    }

    @Override
    public JsonNode loadLegacySpreadGateInputs(String universeKey, String publicationId) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT CASE WHEN json_type(d.row_payload_json, "
                + "'$.scanner_fields.spread_pct') IS NOT NULL "
                + "THEN json_extract(d.row_payload_json, '$.scanner_fields.spread_pct') "
                + "ELSE s.spread_pct_decimal END AS spread_pct "
                + "FROM investiq_equity_summary s "
                + "JOIN investiq_equity_decisions d "
                + "ON d.universe_key = s.universe_key "
                + "AND d.publication_id = s.publication_id "
                + "AND d.instrument_key = s.instrument_key "
                + "AND d.calculation_version = s.calculation_version "
                + "AND d.configuration_hash = s.configuration_hash "
                + "WHERE s.universe_key = ? AND s.publication_id = ? "
                + "AND s.calculation_version = 'LEGACY_IMPORT_V1' "
                + "AND EXISTS (SELECT 1 FROM investiq_equity_publication_pointer p "
                + "WHERE p.universe_key = s.universe_key "
                + "AND p.publication_id = s.publication_id)",
            List.of(universeKey, publicationId)
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned invalid legacy spread-gate inputs.");
        }
        return rows;
    }

    private String summarySelect(boolean includeCount) {
        return "SELECT s.instrument_key, s.mic, s.ticker, s.exchange, s.sector, "
            + "s.calculation_version, s.configuration_hash, s.indicators_json, "
            + decisionScoreExpression() + " AS score, "
            + decisionSignalExpression() + " AS verdict, "
            + "s.horizon, "
            + decisionPassedExpression() + " AS stage2_passed, "
            + "s.last_price_decimal, s.change_pct_decimal, s.return_1d_pct_decimal, "
            + "s.return_1m_pct_decimal, "
            + "s.return_3m_pct_decimal, s.spread_pct_decimal, s.piotroski_f, s.altman_z, "
            + "s.volume_decimal, "
            + "s.promoter_pledge_pct_decimal, s.positive_checks, s.is_fno, s.is_locked, "
            + "s.calculated_at, i.display_name, "
            + "json_extract(d.row_payload_json, '$.gate_why_reason') AS gate_reason, "
            + "json_extract(d.row_payload_json, '$.fund_grade_label') AS fund_grade_label, "
            + "json_extract(d.row_payload_json, '$.history_bars') AS history_bars, "
            + "COALESCE(json_extract(s.indicators_json, '$.rsi_14'), "
            + "json_extract(d.row_payload_json, '$.features.rsi_14')) AS source_rsi_14, "
            + "COALESCE(json_extract(s.indicators_json, '$.rvol_20'), "
            + "json_extract(d.row_payload_json, '$.features.rvol_20')) AS source_rvol_20, "
            + "json_extract(d.row_payload_json, '$.features') AS source_features_json, "
            + "json_extract(d.row_payload_json, '$.scanner_fields') "
            + "AS source_scanner_fields_json, "
            + "json_extract(d.row_payload_json, '$.quote') AS source_quote_json, "
            + "json_extract(d.row_payload_json, '$.quote_status') AS quote_status, "
            + "json_extract(d.row_payload_json, '$.quote.last_trade_price') "
            + "AS source_last_trade_price, "
            + "json_extract(d.row_payload_json, '$.quote.last_trade_at') "
            + "AS source_last_trade_at, "
            + "json_extract(d.row_payload_json, '$.quote.reference_price') "
            + "AS source_reference_price, "
            + "json_extract(d.row_payload_json, '$.quote.reference_date') "
            + "AS source_reference_date, "
            + "json_extract(d.row_payload_json, '$.decision.failed_short') "
            + "AS source_failed_short_json, "
            + "json_extract(d.row_payload_json, '$.decision.failed_long') "
            + "AS source_failed_long_json, "
            + "json_extract(d.row_payload_json, '$.decision.investment_tag') "
            + "AS source_decision_investment_tag, "
            + "json_extract(d.row_payload_json, "
            + "'$.decision.investment_classification.investment_tag') "
            + "AS source_classification_investment_tag"
            + (includeCount ? ", COUNT(*) OVER() AS total_matches " : " ");
    }

    private int countSummaryRows(String from, String where, List<Object> args) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT COUNT(*) AS total_matches " + from + where,
            args
        );
        if (rows == null || !rows.isArray() || rows.size() != 1) {
            throw new IllegalStateException("Turso could not verify the equity summary count.");
        }
        return rows.get(0).path("total_matches").asInt(-1);
    }

    private String summaryFrom() {
        return "FROM investiq_equity_summary s "
            + "JOIN investiq_equity_decisions d "
            + "ON d.universe_key = s.universe_key "
            + "AND d.publication_id = s.publication_id "
            + "AND d.instrument_key = s.instrument_key "
            + "AND d.calculation_version = s.calculation_version "
            + "AND d.configuration_hash = s.configuration_hash "
            + "JOIN investiq_instruments i ON i.instrument_key = s.instrument_key ";
    }

    private String summaryWhere(
        String universeKey,
        String publicationId,
        String marketUniverse,
        JsonNode filters,
        List<Object> args
    ) {
        StringBuilder where = new StringBuilder(
            "WHERE s.universe_key = ? AND s.publication_id = ? "
                + "AND EXISTS (SELECT 1 FROM investiq_equity_publication_pointer p "
                + "WHERE p.universe_key = s.universe_key "
                + "AND p.publication_id = s.publication_id) "
        );
        args.add(universeKey);
        args.add(publicationId);
        String normalizedUniverse = marketUniverse == null
            ? "all"
            : marketUniverse.toLowerCase(Locale.ROOT);
        switch (normalizedUniverse) {
            case "all" -> { }
            case "nse" -> where.append("AND s.mic = 'XNSE' ");
            case "bse" -> where.append("AND s.mic = 'XBOM' ");
            default -> throw new IllegalArgumentException("Summary universe is invalid.");
        }
        if (filters == null || filters.isNull()) {
            return where.toString();
        }
        if (!filters.isObject()) {
            throw new IllegalArgumentException("Summary filters must be a JSON object.");
        }
        JsonNode instrumentKeys = filters.path("instrumentKeys");
        if (instrumentKeys.isArray() && !instrumentKeys.isEmpty()) {
            if (instrumentKeys.size() > 1000) {
                throw new IllegalArgumentException("Too many instrument keys were requested.");
            }
            where.append("AND s.instrument_key IN (")
                .append(String.join(",", java.util.Collections.nCopies(
                    instrumentKeys.size(), "?"
                )))
                .append(") ");
            instrumentKeys.forEach(value -> args.add(value.asText()));
        }
        applyQuickFilter(where, args, filters.path("quickFilter").asText("all"));
        JsonNode columns = filters.path("columns");
        if (!columns.isMissingNode() && !columns.isObject()) {
            throw new IllegalArgumentException("Summary column filters must be a JSON object.");
        }
        if (columns.isObject()) {
            columns.fields().forEachRemaining(entry ->
                applyColumnFilter(where, args, entry.getKey(), entry.getValue())
            );
        }
        return where.toString();
    }

    private void applyQuickFilter(StringBuilder where, List<Object> args, String quickFilter) {
        switch (quickFilter == null ? "all" : quickFilter) {
            case "", "all" -> { }
            case "passed" -> where.append(
                "AND " + decisionPassedExpression() + " = 1 "
                    + "AND (" + decisionSignalExpression() + " IS NULL OR "
                    + "upper(replace(" + decisionSignalExpression()
                    + ", '_', ' ')) <> 'REJECTED') "
            );
            case "ready-ai" -> where.append(
                "AND " + decisionPassedExpression() + " = 1 "
                    + "AND upper(replace(" + decisionSignalExpression()
                    + ", '_', ' ')) IN ('STRONG BUY', 'BUY') "
            );
            case "volume" -> where.append(
                "AND " + decisionPassedExpression() + " = 1 "
                    + "AND (" + decisionSignalExpression() + " IS NULL OR "
                    + "upper(replace(" + decisionSignalExpression()
                    + ", '_', ' ')) <> 'REJECTED') "
                    + "AND " + relativeVolumeExpression() + " >= 1.5 "
            );
            case "compounders" -> where.append(
                "AND " + decisionPassedExpression() + " = 1 "
                    + "AND (" + decisionSignalExpression() + " IS NULL OR "
                    + "upper(replace(" + decisionSignalExpression()
                    + ", '_', ' ')) <> 'REJECTED') "
                    + "AND " + horizonExpression() + " LIKE '%3Y+%' "
                    + "AND s.piotroski_f >= 7 "
            );
            default -> throw new IllegalArgumentException("Summary quick filter is invalid.");
        }
    }

    private void applyColumnFilter(
        StringBuilder where,
        List<Object> args,
        String key,
        JsonNode state
    ) {
        if (!state.isObject()) {
            throw new IllegalArgumentException("A summary column filter is invalid.");
        }
        String text = state.path("text").asText("").trim();
        String selected = state.path("selected").asText("").trim();
        switch (key) {
            case "symbol" -> {
                if (!text.isEmpty()) {
                    where.append("AND (lower(s.ticker) LIKE ? ESCAPE '\\' "
                        + "OR lower(i.display_name) LIKE ? ESCAPE '\\' "
                        + "OR lower(s.exchange) LIKE ? ESCAPE '\\') ");
                    String pattern = "%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%";
                    args.add(pattern);
                    args.add(pattern);
                    args.add(pattern);
                }
            }
            case "signal" -> equalFilter(
                where,
                args,
                "upper(replace(" + decisionSignalExpression() + ", '_', ' '))",
                selected.toUpperCase(Locale.ROOT)
            );
            case "investment_tag" -> equalFilter(
                where, args, horizonExpression(), selected
            );
            case "strength" -> {
                if (!selected.isEmpty()) {
                    double threshold = numeric(selected, "technical strength");
                    where.append("AND s.positive_checks * 100 >= ? * 22 ");
                    args.add(threshold);
                }
            }
            case "fund_grade" -> {
                if (!selected.isEmpty()) {
                    where.append("AND ").append(fundamentalToneExpression()).append(" = ? ");
                    args.add(selected);
                }
            }
            case "price" -> appendRange(where, args, "CAST(s.last_price_decimal AS REAL)", state);
            case "chg" -> {
                if ("up".equals(selected)) {
                    where.append("AND ").append(dailyChangeExpression()).append(" >= 0 ");
                } else if ("down".equals(selected)) {
                    where.append("AND ").append(dailyChangeExpression()).append(" < 0 ");
                }
            }
            case "m1" -> {
                if (!selected.isEmpty()) {
                    where.append("AND CAST(s.return_1m_pct_decimal AS REAL) >= ? ");
                    args.add(numeric(selected, "monthly return"));
                }
            }
            case "vol" -> {
                if (!selected.isEmpty()) {
                    where.append("AND ").append(relativeVolumeExpression()).append(" >= ? ");
                    args.add(numeric(selected, "relative volume"));
                }
            }
            case "rsi" -> appendRange(
                where,
                args,
                rsiExpression(),
                state
            );
            case "gate_why" -> {
                if (!text.isEmpty()) {
                    where.append("AND lower(json_extract(d.row_payload_json, "
                        + "'$.gate_why_reason')) LIKE ? ESCAPE '\\' ");
                    args.add("%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%");
                }
            }
            case "m3", "ai_confidence" -> {
                if ("m3".equals(key)) {
                    appendRange(where, args, "CAST(s.return_3m_pct_decimal AS REAL)", state);
                } else if (!text.isEmpty() || !selected.isEmpty()) {
                    throw new IllegalArgumentException(
                        "AI-thesis filters are user-specific and cannot be applied to shared summaries."
                    );
                }
            }
            default -> {
                if (key.startsWith("raw:")) {
                    appendRawFilter(where, args, key, state);
                } else if (!text.isEmpty() || !selected.isEmpty()
                    || !state.path("min").asText("").isBlank()
                    || !state.path("max").asText("").isBlank()
                    || !state.path("value").asText("").isBlank()) {
                    throw new IllegalArgumentException(
                        "The requested equity summary filter is unsupported: " + key
                    );
                }
            }
        }
    }

    private void appendRawFilter(
        StringBuilder where,
        List<Object> args,
        String key,
        JsonNode state
    ) {
        String[] parts = key.split(":", 3);
        if (parts.length != 3) {
            throw new IllegalArgumentException("A source-field filter path is invalid.");
        }
        String base = switch (parts[1]) {
            case "instrument" -> "$.instrument";
            case "quote" -> "$.quote";
            case "features" -> "$.features";
            case "fundamentals" -> "$.fundamentals";
            case "decision" -> "$.decision";
            case "enrichment" -> "$.enrichment";
            case "macro" -> "$.market_regime";
            default -> throw new IllegalArgumentException(
                "The requested source-field filter is unsupported."
            );
        };
        String[] segments = parts[2].split("\\.", -1);
        if (segments.length > 3
            || java.util.Arrays.stream(segments).anyMatch(
                segment -> !SAFE_JSON_PATH.matcher(segment).matches()
            )) {
            throw new IllegalArgumentException("A source-field filter path is invalid.");
        }
        String expression = "CAST(json_extract(d.row_payload_json, '"
            + base + "." + String.join(".", segments) + "') AS TEXT)";
        String text = state.path("text").asText("").trim();
        String selected = state.path("selected").asText("").trim();
        if (!text.isEmpty()) {
            where.append("AND lower(").append(expression).append(") LIKE ? ESCAPE '\\' ");
            args.add("%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%");
        }
        if (!selected.isEmpty()) {
            where.append("AND ").append(expression).append(" = ? ");
            args.add(selected);
        }
        String minimum = state.path("min").asText("").trim();
        String maximum = state.path("max").asText("").trim();
        if (!minimum.isEmpty()) {
            where.append("AND CAST(").append(expression).append(" AS REAL) >= ? ");
            args.add(numeric(minimum, "source-field minimum"));
        }
        if (!maximum.isEmpty()) {
            where.append("AND CAST(").append(expression).append(" AS REAL) <= ? ");
            args.add(numeric(maximum, "source-field maximum"));
        }
    }

    private void appendRange(
        StringBuilder where,
        List<Object> args,
        String expression,
        JsonNode state
    ) {
        String minimum = state.path("min").asText("").trim();
        String maximum = state.path("max").asText("").trim();
        if (!minimum.isEmpty()) {
            where.append("AND ").append(expression).append(" >= ? ");
            args.add(numeric(minimum, "minimum"));
        }
        if (!maximum.isEmpty()) {
            where.append("AND ").append(expression).append(" <= ? ");
            args.add(numeric(maximum, "maximum"));
        }
    }

    private void equalFilter(
        StringBuilder where,
        List<Object> args,
        String expression,
        String selected
    ) {
        if (!selected.isEmpty()) {
            where.append("AND ").append(expression).append(" = ? ");
            args.add(selected);
        }
    }

    private String decisionSignalExpression() {
        return "COALESCE(s.verdict, "
            + "json_extract(d.row_payload_json, '$.decision.signal_tier'))";
    }

    private String decisionScoreExpression() {
        return "COALESCE(s.score, "
            + "json_extract(d.row_payload_json, '$.decision.score'))";
    }

    private String decisionPassedExpression() {
        return "COALESCE(s.stage2_passed, "
            + "json_extract(d.row_payload_json, '$.decision.passed'))";
    }

    private String dailyChangeExpression() {
        return "COALESCE(NULLIF(CAST(s.change_pct_decimal AS REAL), 0), "
            + "CAST(s.return_1d_pct_decimal AS REAL))";
    }

    private String relativeVolumeExpression() {
        return "COALESCE(CAST(json_extract(s.indicators_json, '$.rvol_20') AS REAL), "
            + "CAST(json_extract(d.row_payload_json, '$.features.rvol_20') AS REAL))";
    }

    private String rsiExpression() {
        return "COALESCE(CAST(json_extract(s.indicators_json, '$.rsi_14') AS REAL), "
            + "CAST(json_extract(d.row_payload_json, '$.features.rsi_14') AS REAL))";
    }

    private String horizonExpression() {
        return "CASE WHEN s.calculation_version = 'LEGACY_IMPORT_V1' THEN "
            + "CASE upper(trim(s.horizon)) "
            + "WHEN 'SHORT + LONG' THEN '3–12M • 3Y+' "
            + "WHEN 'SHORT-TERM' THEN '3–12M' WHEN 'SHORT_TERM' THEN '3–12M' "
            + "WHEN 'LONG-TERM' THEN '3Y+' WHEN 'LONG_TERM' THEN '3Y+' "
            + "WHEN 'REJECT' THEN 'REJECT' ELSE 'REJECT' END "
            + "ELSE s.horizon END";
    }

    private String sortExpression(String sort) {
        return switch (sort == null ? "" : sort) {
            case "symbol" -> "lower(coalesce(s.ticker, '') || ' ' "
                + "|| coalesce(i.display_name, '') || ' (' || coalesce(s.exchange, '') || ')')";
            case "signal" -> "CASE upper(replace(" + decisionSignalExpression()
                + ", '_', ' ')) WHEN 'ADD / STRONG BUY' THEN 5 "
                + "WHEN 'STRONG BUY' THEN 4 WHEN 'BUY' THEN 3 "
                + "WHEN 'WATCH' THEN 2 WHEN 'HOLD' THEN 2 WHEN 'SELL' THEN 1 "
                + "WHEN 'STRONG SELL' THEN 0 WHEN 'NOT RATED' THEN -1 ELSE -2 END "
                + "* 1000 + coalesce(" + decisionScoreExpression() + ", 0)";
            case "investment_tag" -> horizonExpression();
            case "strength" -> "s.positive_checks";
            case "fund_grade" -> "CASE (" + fundamentalToneExpression() + ")"
                + " WHEN 'positive' THEN 3 WHEN 'warning' THEN 2 "
                + "WHEN 'negative' THEN 1 ELSE 0 END";
            case "price" -> "CAST(s.last_price_decimal AS REAL)";
            case "chg" -> dailyChangeExpression();
            case "m1" -> "CAST(s.return_1m_pct_decimal AS REAL)";
            case "m3" -> "CAST(s.return_3m_pct_decimal AS REAL)";
            case "vol" -> relativeVolumeExpression();
            case "rsi" -> rsiExpression();
            case "gate_why" -> "json_extract(d.row_payload_json, '$.gate_why_reason')";
            case "ai_confidence" -> throw new IllegalArgumentException(
                "AI-thesis sorting is user-specific and cannot be applied to shared summaries."
            );
            default -> {
                if (sort != null && sort.startsWith("raw:")) {
                    yield rawSortExpression(sort);
                }
                throw new IllegalArgumentException("Summary sort field is invalid.");
            }
        };
    }

    private String rawSortExpression(String sort) {
        String[] parts = sort.split(":", 3);
        if (parts.length != 3) {
            throw new IllegalArgumentException("A source-field sort path is invalid.");
        }
        String base = switch (parts[1]) {
            case "instrument" -> "$.instrument";
            case "quote" -> "$.quote";
            case "features" -> "$.features";
            case "fundamentals" -> "$.fundamentals";
            case "decision" -> "$.decision";
            case "enrichment" -> "$.enrichment";
            case "macro" -> "$.market_regime";
            default -> throw new IllegalArgumentException("The source-field sort is unsupported.");
        };
        String[] segments = parts[2].split("\\.", -1);
        if (segments.length > 3
            || java.util.Arrays.stream(segments).anyMatch(
                segment -> !SAFE_JSON_PATH.matcher(segment).matches()
            )) {
            throw new IllegalArgumentException("A source-field sort path is invalid.");
        }
        return "json_extract(d.row_payload_json, '"
            + base + "." + String.join(".", segments) + "')";
    }

    private String fundamentalToneExpression() {
        return "CASE WHEN s.piotroski_f IS NULL AND s.altman_z IS NULL THEN 'neutral' "
            + "WHEN (s.piotroski_f IS NOT NULL AND s.piotroski_f < 4) "
            + "OR (s.altman_z IS NOT NULL AND s.altman_z < 1.81) THEN 'negative' "
            + "WHEN s.piotroski_f >= 6 AND s.altman_z >= 2.6 THEN 'positive' "
            + "ELSE 'warning' END";
    }

    private double numeric(String value, String label) {
        try {
            double parsed = Double.parseDouble(value);
            if (!Double.isFinite(parsed)) {
                throw new NumberFormatException("non-finite");
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("The summary " + label + " is invalid.");
        }
    }

    private String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    @Override
    public JsonNode loadSummaryDetails(
        String universeKey,
        String publicationId,
        String instrumentKey
    ) {
        String now = Instant.now().toString();
        String sql = "SELECT s.instrument_key, s.mic, s.ticker, s.exchange, s.sector, "
            + "s.calculation_version, s.configuration_hash, s.indicators_json, "
            + decisionScoreExpression() + " AS score, "
            + decisionSignalExpression() + " AS verdict, "
            + "s.horizon, "
            + decisionPassedExpression() + " AS stage2_passed, "
            + "s.last_price_decimal, s.change_pct_decimal, s.return_1d_pct_decimal, "
            + "s.return_1m_pct_decimal, "
            + "s.return_3m_pct_decimal, s.spread_pct_decimal, s.piotroski_f, s.altman_z, "
            + "s.volume_decimal, "
            + "s.promoter_pledge_pct_decimal, s.positive_checks, s.is_fno, s.is_locked, "
            + "s.calculated_at, d.row_payload_json, i.display_name, i.isin, i.segment, "
            + "COALESCE(json_extract(s.indicators_json, '$.rsi_14'), "
            + "json_extract(d.row_payload_json, '$.features.rsi_14')) AS source_rsi_14, "
            + "COALESCE(json_extract(s.indicators_json, '$.rvol_20'), "
            + "json_extract(d.row_payload_json, '$.features.rvol_20')) AS source_rvol_20, "
            + "json_extract(d.row_payload_json, '$.features') AS source_features_json, "
            + "json_extract(d.row_payload_json, '$.scanner_fields') "
            + "AS source_scanner_fields_json, "
            + "json_extract(d.row_payload_json, '$.quote') AS source_quote_json, "
            + "json_extract(d.row_payload_json, '$.decision.failed_short') "
            + "AS source_failed_short_json, "
            + "json_extract(d.row_payload_json, '$.decision.failed_long') "
            + "AS source_failed_long_json, "
            + "json_extract(d.row_payload_json, '$.decision.investment_tag') "
            + "AS source_decision_investment_tag, "
            + "json_extract(d.row_payload_json, "
            + "'$.decision.investment_classification.investment_tag') "
            + "AS source_classification_investment_tag, "
            + "i.instrument_type, i.provider_ids_json, i.source_payload_json, "
            + "q.quote_payload_json AS quote_source_json, h.candles_json, "
            + "(SELECT f.payload_json FROM investiq_equity_fundamentals f "
            + "WHERE f.instrument_key = s.instrument_key AND f.source = 'YAHOO_QUERY' "
            + "ORDER BY f.last_success_at DESC LIMIT 1) AS fundamentals_source_json, "
            + "(SELECT json_group_object(e.source, json(e.payload_json)) "
            + "FROM investiq_equity_enrichment e WHERE e.instrument_key = s.instrument_key "
            + "AND e.expires_at >= ?) AS enrichment_source_json "
            + "FROM investiq_equity_summary s "
            + "JOIN investiq_equity_decisions d "
            + "ON d.universe_key = s.universe_key "
            + "AND d.publication_id = s.publication_id "
            + "AND d.instrument_key = s.instrument_key "
            + "AND d.calculation_version = s.calculation_version "
            + "AND d.configuration_hash = s.configuration_hash "
            + "JOIN investiq_instruments i ON i.instrument_key = s.instrument_key "
            + "LEFT JOIN investiq_equity_prices q "
            + "ON q.instrument_key = s.instrument_key AND q.source = 'UPSTOX' "
            + "LEFT JOIN investiq_equity_history h "
            + "ON h.instrument_key = s.instrument_key AND h.source = 'UPSTOX' "
            + "WHERE s.universe_key = ? AND s.publication_id = ? "
            + "AND s.instrument_key = ? AND EXISTS (SELECT 1 "
            + "FROM investiq_equity_publication_pointer p "
            + "WHERE p.universe_key = s.universe_key "
            + "AND p.publication_id = s.publication_id) LIMIT 1";
        return firstRow(turso.executeScheduledJobStatement(
            sql,
            List.of(now, universeKey, publicationId, instrumentKey)
        ));
    }

    @Override
    public JsonNode loadPublishedCatalog(String universeKey, String publicationId) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT s.instrument_key, s.ticker, s.exchange, s.sector, s.is_fno "
                + "FROM investiq_equity_summary s "
                + "WHERE s.universe_key = ? AND s.publication_id = ? "
                + "AND EXISTS (SELECT 1 FROM investiq_equity_publication_pointer p "
                + "WHERE p.universe_key = s.universe_key "
                + "AND p.publication_id = s.publication_id) "
                + "ORDER BY s.instrument_key LIMIT ?",
            List.of(universeKey, publicationId, 10_000)
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned an invalid equity summary catalog.");
        }
        return rows;
    }

    @Override
    public JsonNode loadPriorityEnrichmentCandidates(
        String universeKey,
        String publicationId,
        int limit
    ) {
        if (limit < 1 || limit > 10_000) {
            throw new IllegalArgumentException(
                "Priority enrichment candidate limit is outside supported bounds."
            );
        }
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT s.instrument_key, s.ticker, s.exchange, s.is_fno, "
                + "s.last_price_decimal, s.volume_decimal, s.adx_14 "
                + "FROM investiq_equity_summary s "
                + "JOIN investiq_equity_publications p "
                + "ON p.universe_key = s.universe_key "
                + "AND p.publication_id = s.publication_id AND p.status = 'READY' "
                + "JOIN investiq_equity_publication_pointer a "
                + "ON a.universe_key = s.universe_key "
                + "AND a.publication_id = s.publication_id "
                + "WHERE s.universe_key = ? AND s.publication_id = ? "
                + "ORDER BY s.instrument_key LIMIT ?",
            List.of(universeKey, publicationId, limit)
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException(
                "Turso returned invalid priority enrichment candidates."
            );
        }
        return rows;
    }

    private JsonNode firstRow(JsonNode rows) {
        return rows != null && rows.isArray() && !rows.isEmpty() ? rows.get(0) : null;
    }

    @Override
    public void createStagingPublication(
        String universeKey,
        String publicationId,
        int totalSymbols,
        String contentHash,
        JsonNode stats
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "INSERT INTO investiq_equity_publications "
                + "(universe_key, publication_id, source, published_at, total_symbols, "
                + "stats_json, status, content_hash, source_version, synced_at) "
                + "VALUES (?, ?, 'INVESTIQ_JAVA', ?, ?, ?, 'STAGING', ?, "
                + "'jev-stage2-v1', ?) ON CONFLICT(universe_key, publication_id) "
                + "DO NOTHING RETURNING publication_id",
            List.of(
                universeKey,
                publicationId,
                Instant.now().toString(),
                totalSymbols,
                json(stats),
                contentHash,
                Instant.now().toString()
            )
        );
        if (rows == null || !rows.isArray() || rows.size() != 1) {
            JsonNode existing = turso.executeScheduledJobStatement(
                "SELECT status, total_symbols, content_hash FROM investiq_equity_publications "
                    + "WHERE universe_key = ? AND publication_id = ? LIMIT 1",
                List.of(universeKey, publicationId)
            );
            if (existing == null || !existing.isArray() || existing.size() != 1
                || !List.of("STAGING", "READY").contains(
                    text(existing.get(0), "status")
                )
                || existing.get(0).path("total_symbols").asInt(-1) != totalSymbols
                || !contentHash.equals(text(existing.get(0), "content_hash"))) {
                throw new IllegalStateException(
                    "Could not create a valid staged equity publication."
                );
            }
        }
    }

    @Override
    public void writeRows(String universeKey, String publicationId, List<JsonNode> rows) {
        for (int start = 0; start < rows.size(); start += WRITE_BATCH_SIZE) {
            List<JsonNode> batch = rows.subList(
                start,
                Math.min(start + WRITE_BATCH_SIZE, rows.size())
            );
            writeDecisions(universeKey, publicationId, batch);
            writeSummaries(universeKey, publicationId, batch);
        }
    }

    @Override
    public boolean validate(String universeKey, String publicationId, int expectedRows) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT "
                + "(SELECT COUNT(*) FROM investiq_equity_decisions "
                + "WHERE universe_key = ? AND publication_id = ?) AS decisions_count, "
                + "(SELECT COUNT(*) FROM investiq_equity_summary "
                + "WHERE universe_key = ? AND publication_id = ?) AS summaries_count",
            List.of(universeKey, publicationId, universeKey, publicationId)
        );
        return rows != null && rows.isArray() && rows.size() == 1
            && rows.get(0).path("decisions_count").asInt(-1) == expectedRows
            && rows.get(0).path("summaries_count").asInt(-1) == expectedRows;
    }

    @Override
    public void activate(
        String universeKey,
        String publicationId,
        String leaseKey,
        String leaseOwner
    ) {
        requireLeaseIdentity(leaseKey, leaseOwner);
        JsonNode ready = turso.executeScheduledJobStatement(
            "UPDATE investiq_equity_publications SET status = 'READY', "
                + "synced_at = ? WHERE universe_key = ? AND publication_id = ? "
                + "AND status IN ('STAGING', 'READY') RETURNING publication_id",
            List.of(Instant.now().toString(), universeKey, publicationId)
        );
        if (ready == null || !ready.isArray() || ready.size() != 1) {
            throw new IllegalStateException("Staged equity publication is not ready.");
        }
        String previousPublicationId = pointerPublicationId(universeKey);
        pointToPublication(universeKey, publicationId, leaseKey, leaseOwner);
        try {
            activatePublicationFlags(universeKey, publicationId);
        } catch (RuntimeException activationFailure) {
            try {
                if (previousPublicationId != null) {
                    restorePublicationFlags(universeKey, previousPublicationId);
                    pointToPublication(
                        universeKey, previousPublicationId, leaseKey, leaseOwner
                    );
                } else {
                    restorePublicationFlags(universeKey, null);
                    clearPointer(universeKey, leaseKey, leaseOwner);
                }
            } catch (RuntimeException ignored) {
                throw new IllegalStateException(
                    "Publication activation failed and the previous active state "
                        + "could not be restored.",
                    activationFailure
                );
            }
            throw activationFailure;
        }
    }

    private String pointerPublicationId(String universeKey) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT publication_id FROM investiq_equity_publication_pointer "
                + "WHERE universe_key = ? LIMIT 1",
            List.of(universeKey)
        );
        return rows != null && rows.isArray() && !rows.isEmpty()
            ? text(rows.get(0), "publication_id")
            : null;
    }

    private void activatePublicationFlags(
        String universeKey,
        String publicationId
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "UPDATE investiq_equity_publications "
                + "SET is_active = CASE WHEN publication_id = ? THEN 1 ELSE 0 END "
                + "WHERE universe_key = ? "
                + "AND (publication_id = ? OR is_active = 1) "
                + "RETURNING publication_id",
            List.of(publicationId, universeKey, publicationId)
        );
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            throw new IllegalStateException(
                "The active equity publication flags were not updated."
            );
        }
    }

    private void restorePublicationFlags(
        String universeKey,
        String previousPublicationId
    ) {
        turso.executeScheduledJobStatement(
            "UPDATE investiq_equity_publications "
                + "SET is_active = CASE WHEN ? IS NOT NULL "
                + "AND publication_id = ? THEN 1 ELSE 0 END "
                + "WHERE universe_key = ?",
            List.of(previousPublicationId, previousPublicationId, universeKey)
        );
    }

    private void clearPointer(
        String universeKey,
        String leaseKey,
        String leaseOwner
    ) {
        String now = DATABASE_TIMESTAMP.format(Instant.now());
        JsonNode rows = turso.executeScheduledJobStatement(
            "DELETE FROM investiq_equity_publication_pointer "
                + "WHERE universe_key = ? "
                + "AND EXISTS (SELECT 1 FROM investiq_job_leases "
                + "WHERE lease_key = ? AND owner = ? AND expires_at > ?) "
                + "RETURNING universe_key",
            List.of(universeKey, leaseKey, leaseOwner, now)
        );
        if (rows == null || !rows.isArray() || rows.size() != 1) {
            throw new IllegalStateException(
                "The failed activation pointer could not be cleared."
            );
        }
    }

    @Override
    public void rollback(
        String universeKey,
        String publicationId,
        String leaseKey,
        String leaseOwner
    ) {
        requireLeaseIdentity(leaseKey, leaseOwner);
        pointToPublication(universeKey, publicationId, leaseKey, leaseOwner);
        activatePublicationFlags(universeKey, publicationId);
    }

    private void pointToPublication(
        String universeKey,
        String publicationId,
        String leaseKey,
        String leaseOwner
    ) {
        String now = DATABASE_TIMESTAMP.format(Instant.now());
        JsonNode rows = turso.executeScheduledJobStatement(
            "INSERT INTO investiq_equity_publication_pointer "
                + "(universe_key, publication_id, updated_at) "
                + "SELECT ?, ?, ? WHERE EXISTS (SELECT 1 "
                + "FROM investiq_equity_publications WHERE universe_key = ? "
                + "AND publication_id = ? AND status = 'READY') "
                + "AND EXISTS (SELECT 1 FROM investiq_job_leases "
                + "WHERE lease_key = ? AND owner = ? AND expires_at > ?) "
                + "ON CONFLICT(universe_key) DO UPDATE SET "
                + "publication_id = excluded.publication_id, updated_at = excluded.updated_at "
                + "WHERE EXISTS (SELECT 1 FROM investiq_job_leases "
                + "WHERE lease_key = ? AND owner = ? AND expires_at > ?) "
                + "RETURNING publication_id",
            List.of(
                universeKey, publicationId, now,
                universeKey, publicationId,
                leaseKey, leaseOwner, now,
                leaseKey, leaseOwner, now
            )
        );
        if (rows == null || !rows.isArray() || rows.size() != 1) {
            throw new IllegalStateException(
                "The active equity publication pointer was not updated."
            );
        }
    }

    private void requireLeaseIdentity(String leaseKey, String leaseOwner) {
        if (leaseKey == null || leaseKey.isBlank()
            || leaseOwner == null || leaseOwner.isBlank()) {
            throw new IllegalArgumentException("A publication lease identity is required.");
        }
    }

    private void writeDecisions(
        String universeKey,
        String publicationId,
        List<JsonNode> rows
    ) {
        List<String> columns = List.of(
            "universe_key", "publication_id", "instrument_key",
            "calculation_version", "configuration_hash", "input_hash", "ticker",
            "exchange", "score", "verdict", "horizon", "stage2_passed",
            "last_price_decimal", "row_payload_json", "legacy_source_row_json",
            "content_hash", "source_updated_at", "synced_at"
        );
        String sql = insertSql(
            "investiq_equity_decisions",
            columns,
            "universe_key, publication_id, instrument_key, calculation_version, "
                + "configuration_hash",
            List.of(
                "input_hash", "ticker", "exchange", "score", "verdict", "horizon",
                "stage2_passed", "last_price_decimal", "row_payload_json",
                "legacy_source_row_json", "content_hash", "source_updated_at", "synced_at"
            ),
            "content_hash",
            rows.size()
        );
        List<Object> args = new ArrayList<>(rows.size() * columns.size());
        String now = Instant.now().toString();
        for (JsonNode row : rows) {
            JsonNode decision = row.path("decision");
            args.add(universeKey);
            args.add(publicationId);
            args.add(text(row, "instrument_key"));
            args.add(text(decision, "calculation_version"));
            args.add(text(decision, "configuration_hash"));
            args.add(text(decision, "input_hash"));
            args.add(text(row, "ticker"));
            args.add(text(row, "exchange"));
            args.add(number(decision, "score"));
            args.add(text(decision, "verdict"));
            args.add(text(decision, "horizon"));
            args.add(booleanInteger(decision, "stage2_passed"));
            args.add(text(decision, "last_price_decimal"));
            args.add(json(decision.path("row_payload")));
            args.add(json(decision.path("legacy_source_row")));
            args.add(text(decision, "content_hash"));
            args.add(text(decision, "source_updated_at"));
            args.add(now);
        }
        executePublicationUpsertWithSingleRetry(sql, args);
    }

    private void writeSummaries(
        String universeKey,
        String publicationId,
        List<JsonNode> rows
    ) {
        List<String> columns = List.of(
            "universe_key", "publication_id", "instrument_key",
            "calculation_version", "configuration_hash", "mic", "ticker",
            "exchange", "sector", "indicators_json", "input_hashes_json",
            "calculated_at", "score", "verdict", "horizon", "stage2_passed",
            "last_price_decimal", "change_pct_decimal", "volume_decimal",
            "spread_pct_decimal", "turnover_20d_decimal", "adx_14",
            "choppiness_14", "piotroski_f", "altman_z", "promoter_pledge_pct_decimal",
            "positive_checks", "return_1d_pct_decimal", "return_1m_pct_decimal",
            "return_3m_pct_decimal", "is_fno", "is_locked", "content_hash",
            "source_updated_at", "synced_at"
        );
        String sql = insertSql(
            "investiq_equity_summary",
            columns,
            "universe_key, publication_id, instrument_key",
            columns.subList(3, columns.size() - 1),
            "content_hash",
            rows.size()
        );
        List<Object> args = new ArrayList<>(rows.size() * columns.size());
        String now = Instant.now().toString();
        for (JsonNode row : rows) {
            JsonNode summary = row.path("summary");
            args.add(universeKey);
            args.add(publicationId);
            args.add(text(row, "instrument_key"));
            args.add(text(summary, "calculation_version"));
            args.add(text(summary, "configuration_hash"));
            args.add(text(row, "mic"));
            args.add(text(row, "ticker"));
            args.add(text(row, "exchange"));
            args.add(text(summary, "sector"));
            args.add(json(summary.path("indicators")));
            args.add(json(summary.path("input_hashes")));
            args.add(text(summary, "calculated_at"));
            args.add(number(summary, "score"));
            args.add(text(summary, "verdict"));
            args.add(text(summary, "horizon"));
            args.add(booleanInteger(summary, "stage2_passed"));
            args.add(text(summary, "last_price_decimal"));
            args.add(text(summary, "change_pct_decimal"));
            args.add(text(summary, "volume_decimal"));
            args.add(text(summary, "spread_pct_decimal"));
            args.add(text(summary, "turnover_20d_decimal"));
            args.add(number(summary, "adx_14"));
            args.add(number(summary, "choppiness_14"));
            args.add(number(summary, "piotroski_f"));
            args.add(number(summary, "altman_z"));
            args.add(text(summary, "promoter_pledge_pct_decimal"));
            args.add(integer(summary, "positive_checks"));
            args.add(text(summary, "return_1d_pct_decimal"));
            args.add(text(summary, "return_1m_pct_decimal"));
            args.add(text(summary, "return_3m_pct_decimal"));
            args.add(booleanInteger(summary, "is_fno"));
            args.add(booleanInteger(summary, "is_locked"));
            args.add(text(summary, "content_hash"));
            args.add(text(summary, "source_updated_at"));
            args.add(now);
        }
        executePublicationUpsertWithSingleRetry(sql, args);
    }

    private void executePublicationUpsertWithSingleRetry(
        String sql,
        List<Object> args
    ) {
        try {
            turso.executeScheduledJobStatement(sql, args);
        } catch (RuntimeException failure) {
            if (Thread.currentThread().isInterrupted() || !hasTransportFailure(failure)) {
                throw failure;
            }
            try {
                turso.executeScheduledJobStatement(sql, args);
            } catch (RuntimeException retryFailure) {
                if (retryFailure != failure) {
                    retryFailure.addSuppressed(failure);
                }
                throw retryFailure;
            }
        }
    }

    private boolean hasTransportFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private String insertSql(
        String table,
        List<String> columns,
        String conflictColumns,
        List<String> updateColumns,
        String hashColumn,
        int rowCount
    ) {
        String row = "(" + String.join(
            ", ",
            java.util.Collections.nCopies(columns.size(), "?")
        ) + ")";
        String values = String.join(
            ", ",
            java.util.Collections.nCopies(rowCount, row)
        );
        String update = updateColumns.stream()
            .map(column -> column + " = excluded." + column)
            .collect(java.util.stream.Collectors.joining(", "));
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES "
            + values + " ON CONFLICT(" + conflictColumns + ") DO UPDATE SET " + update
            + " WHERE " + table + "." + hashColumn + " IS NOT excluded." + hashColumn
            + " RETURNING 1 AS changed";
    }

    private String json(JsonNode value) {
        return value == null || value.isMissingNode() || value.isNull()
            ? "{}"
            : value.toString();
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull()
            ? null
            : value.asText();
    }

    private Object number(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        return value.isNumber() ? value.decimalValue() : value.asText();
    }

    private Integer integer(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull()
            ? null
            : value.asInt();
    }

    private Integer booleanInteger(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull()
            ? null
            : value.asBoolean() ? 1 : 0;
    }
}
