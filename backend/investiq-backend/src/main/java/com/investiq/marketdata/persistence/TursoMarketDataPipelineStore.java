package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.service.MarketDataInstrument;
import com.investiq.marketdata.service.MarketDataCache;
import com.investiq.marketdata.service.MarketDataCache.Kind;
import com.investiq.marketdata.service.MarketDataContentHash;
import com.investiq.marketdata.service.MarketDataPipelineDataset;
import com.investiq.marketdata.service.MarketDataPipelineRecord;
import com.investiq.marketdata.service.MarketDataPipelineStore;
import com.investiq.marketdata.service.MarketDataPipelineStore.HistorySourceSummary;
import com.investiq.marketdata.service.LegacyInstrumentIdentityMapping;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class TursoMarketDataPipelineStore implements MarketDataPipelineStore {
    private final HttpTursoResearchRepository turso;
    private final ObjectMapper objectMapper;
    private final int batchSize;
    private final int maxBatchBytes;
    private final MarketDataCache cache;

    @Autowired
    public TursoMarketDataPipelineStore(
        HttpTursoResearchRepository turso,
        ObjectMapper objectMapper,
        @Value("${investiq.market-data.write-batch-size:100}") int batchSize,
        @Value("${investiq.market-data.max-batch-bytes:4194304}") int maxBatchBytes,
        MarketDataCache cache
    ) {
        if (batchSize < 1 || maxBatchBytes < 1 || cache == null) {
            throw new IllegalArgumentException("Pipeline batch limits must be positive.");
        }
        this.turso = turso;
        this.objectMapper = objectMapper;
        this.batchSize = batchSize;
        this.maxBatchBytes = maxBatchBytes;
        this.cache = cache;
    }

    public TursoMarketDataPipelineStore(
        HttpTursoResearchRepository turso,
        ObjectMapper objectMapper,
        int batchSize,
        int maxBatchBytes
    ) {
        this(
            turso,
            objectMapper,
            batchSize,
            maxBatchBytes,
            new MarketDataCache(Clock.systemUTC(), 256, 16L * 1024 * 1024)
        );
    }

    @Override
    public List<MarketDataInstrument> loadInstrumentsAfter(String cursor, int limit) {
        return loadInstrumentPage(cursor, limit, false);
    }

    @Override
    public List<MarketDataInstrument> loadCanonicalInstrumentsAfter(String cursor, int limit) {
        return loadInstrumentPage(cursor, limit, true);
    }

    private List<MarketDataInstrument> loadInstrumentPage(
        String cursor,
        int limit,
        boolean canonicalOnly
    ) {
        if (limit < 1) {
            throw new IllegalArgumentException("Instrument page size must be positive.");
        }
        String identityFilter = canonicalOnly
            ? "AND identity_source = 'UPSTOX' "
                + "AND (instrument_key LIKE 'NSE_EQ|%' "
                + "OR instrument_key LIKE 'BSE_EQ|%') "
            : "";
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT instrument_key, ticker, exchange, mic, source_payload_json, "
                + "provider_ids_json, "
                + "(SELECT status FROM investiq_source_sync_state "
                + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                + "LIMIT 1) AS instrument_catalog_status, "
                + "(SELECT source_version FROM investiq_source_sync_state "
                + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                + "LIMIT 1) AS instrument_catalog_source_version, "
                + "(SELECT last_succeeded_at FROM investiq_source_sync_state "
                + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                + "LIMIT 1) AS instrument_catalog_last_succeeded_at "
                + "FROM investiq_instruments "
                + "WHERE is_active = 1 "
                + identityFilter
                + "AND instrument_key > ? "
                + "ORDER BY instrument_key LIMIT ?",
            List.of(cursor == null ? "" : cursor, limit)
        );
        List<MarketDataInstrument> instruments = new ArrayList<>();
        for (JsonNode row : rows) {
            instruments.add(instrumentFromRow(row));
        }
        return List.copyOf(instruments);
    }

    @Override
    public List<MarketDataInstrument> loadInstrumentsByKeys(List<String> instrumentKeys) {
        return loadInstrumentsByKeys(instrumentKeys, false);
    }

    @Override
    public List<MarketDataInstrument> loadActiveCanonicalInstrumentsByKeys(
        List<String> instrumentKeys
    ) {
        return loadInstrumentsByKeys(instrumentKeys, true);
    }

    private List<MarketDataInstrument> loadInstrumentsByKeys(
        List<String> instrumentKeys,
        boolean canonicalOnly
    ) {
        List<String> keys = instrumentKeys == null
            ? List.of()
            : instrumentKeys.stream().filter(key -> key != null && !key.isBlank())
                .distinct().toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        List<MarketDataInstrument> instruments = new ArrayList<>();
        for (int start = 0; start < keys.size(); start += 300) {
            List<String> page = keys.subList(start, Math.min(start + 300, keys.size()));
            String placeholders = String.join(
                ", ",
                java.util.Collections.nCopies(page.size(), "?")
            );
            JsonNode rows = turso.executeScheduledJobStatement(
                "SELECT instrument_key, ticker, exchange, mic, source_payload_json, "
                    + "provider_ids_json, "
                    + "(SELECT status FROM investiq_source_sync_state "
                    + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                    + "LIMIT 1) AS instrument_catalog_status, "
                    + "(SELECT source_version FROM investiq_source_sync_state "
                    + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                    + "LIMIT 1) AS instrument_catalog_source_version, "
                    + "(SELECT last_succeeded_at FROM investiq_source_sync_state "
                    + "WHERE source = 'UPSTOX+BSE' AND dataset = 'INSTRUMENT_CATALOG' "
                    + "LIMIT 1) AS instrument_catalog_last_succeeded_at "
                    + "FROM investiq_instruments WHERE is_active = 1 "
                    + (canonicalOnly ? "AND identity_source = 'UPSTOX' " : "")
                    + "AND instrument_key IN (" + placeholders + ") "
                    + "ORDER BY instrument_key",
                new ArrayList<>(page)
            );
            if (rows == null || !rows.isArray()) {
                throw new IllegalStateException(
                    "Turso returned invalid requested instruments."
                );
            }
            for (JsonNode row : rows) {
                instruments.add(instrumentFromRow(row));
            }
        }
        return List.copyOf(instruments);
    }

    @Override
    public List<LegacyInstrumentIdentityMapping> loadVerifiedLegacyInstrumentMappings() {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT legacy.instrument_key AS legacy_instrument_key, "
                + "legacy.identity_source AS legacy_identity_source, "
                + "legacy.ticker AS legacy_ticker, "
                + "legacy.exchange AS legacy_exchange, "
                + "legacy.mic AS legacy_mic, "
                + "legacy.trading_symbol AS legacy_trading_symbol, "
                + "legacy.isin AS legacy_isin, "
                + "legacy.provider_ids_json AS legacy_provider_ids_json, "
                + "canonical.instrument_key AS canonical_instrument_key, "
                + "canonical.identity_source AS canonical_identity_source, "
                + "canonical.ticker AS canonical_ticker, "
                + "canonical.exchange AS canonical_exchange, "
                + "canonical.mic AS canonical_mic, "
                + "canonical.trading_symbol AS canonical_trading_symbol, "
                + "canonical.isin AS canonical_isin "
                + "FROM investiq_instruments legacy "
                + "JOIN investiq_instruments canonical "
                + "ON canonical.instrument_key = "
                + "json_extract(legacy.provider_ids_json, '$.legacy_gghp') "
                + "WHERE legacy.is_active = 1 AND canonical.is_active = 1 "
                + "AND legacy.identity_source = 'LEGACY_GGHP' "
                + "AND canonical.identity_source = 'UPSTOX'",
            List.of()
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException(
                "Turso returned invalid legacy instrument identity mappings."
            );
        }
        List<LegacyInstrumentIdentityMapping> mappings = new ArrayList<>();
        for (JsonNode row : rows) {
            LegacyInstrumentIdentityMapping.verified(
                objectMapper,
                nullableText(row.path("legacy_instrument_key")),
                nullableText(row.path("legacy_identity_source")),
                nullableText(row.path("legacy_ticker")),
                nullableText(row.path("legacy_exchange")),
                nullableText(row.path("legacy_mic")),
                nullableText(row.path("legacy_trading_symbol")),
                nullableText(row.path("legacy_isin")),
                nullableText(row.path("legacy_provider_ids_json")),
                nullableText(row.path("canonical_instrument_key")),
                nullableText(row.path("canonical_identity_source")),
                nullableText(row.path("canonical_ticker")),
                nullableText(row.path("canonical_exchange")),
                nullableText(row.path("canonical_mic")),
                nullableText(row.path("canonical_trading_symbol")),
                nullableText(row.path("canonical_isin"))
            ).ifPresent(mappings::add);
        }
        return List.copyOf(mappings);
    }

    @Override
    public java.util.Set<String> loadFreshEnrichmentKeys(
        String source,
        List<String> instrumentKeys,
        Instant now
    ) {
        if (source == null || source.isBlank() || now == null) {
            throw new IllegalArgumentException(
                "Enrichment freshness requires a source and timestamp."
            );
        }
        List<String> keys = instrumentKeys == null
            ? List.of()
            : instrumentKeys.stream().filter(key -> key != null && !key.isBlank())
                .distinct().toList();
        if (keys.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> fresh = new java.util.LinkedHashSet<>();
        for (int start = 0; start < keys.size(); start += 300) {
            List<String> page = keys.subList(start, Math.min(start + 300, keys.size()));
            String placeholders = String.join(
                ", ",
                java.util.Collections.nCopies(page.size(), "?")
            );
            List<Object> args = new ArrayList<>(page.size() + 2);
            args.add(source);
            args.add(timestamp(now));
            args.addAll(page);
            JsonNode rows = turso.executeScheduledJobStatement(
                "SELECT DISTINCT instrument_key FROM investiq_equity_enrichment "
                    + "WHERE source = ? AND expires_at > ? "
                    + "AND instrument_key IN (" + placeholders + ")",
                args
            );
            if (rows == null || !rows.isArray()) {
                throw new IllegalStateException(
                    "Turso returned invalid enrichment freshness rows."
                );
            }
            rows.forEach(row -> {
                String key = nullableText(row.path("instrument_key"));
                if (key != null) {
                    fresh.add(key);
                }
            });
        }
        return java.util.Set.copyOf(fresh);
    }

    private MarketDataInstrument instrumentFromRow(JsonNode row) {
        return new MarketDataInstrument(
            row.path("instrument_key").asText(),
            row.path("ticker").asText(),
            row.path("exchange").asText(),
            row.path("mic").asText(),
            row.path("source_payload_json").asText(),
            row.path("provider_ids_json").asText(),
            nullableText(row.path("instrument_catalog_status")),
            nullableText(row.path("instrument_catalog_source_version")),
            parseInstant(row.path("instrument_catalog_last_succeeded_at"))
        );
    }

    private String nullableText(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode()
            ? null
            : value.asText();
    }

    private Instant parseInstant(JsonNode value) {
        String timestamp = nullableText(value);
        if (timestamp == null || timestamp.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(timestamp);
        } catch (java.time.format.DateTimeParseException ignored) {
            return null;
        }
    }

    @Override
    public JsonNode loadCheckpoint(
        String source,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT checkpoint_json FROM investiq_source_sync_state "
                + "WHERE source = ? AND dataset = ? LIMIT 1",
            List.of(source, dataset.name())
        );
        if (!rows.isArray() || rows.isEmpty()
            || rows.get(0).path("checkpoint_json").isNull()) {
            return null;
        }
        try {
            return objectMapper.readTree(rows.get(0).path("checkpoint_json").asText());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                "Stored market-data checkpoint is invalid JSON.",
                exception
            );
        }
    }

    @Override
    public String loadCheckpointStatus(
        String source,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT status FROM investiq_source_sync_state "
                + "WHERE source = ? AND dataset = ? LIMIT 1",
            List.of(source, dataset.name())
        );
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return null;
        }
        return nullableText(rows.get(0).path("status"));
    }

    @Override
    public String loadCheckpointSourceVersion(
        String source,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT source_version FROM investiq_source_sync_state "
                + "WHERE source = ? AND dataset = ? LIMIT 1",
            List.of(source, dataset.name())
        );
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return null;
        }
        return nullableText(rows.get(0).path("source_version"));
    }

    @Override
    public Map<String, JsonNode> loadHistories(
        String source,
        List<String> instrumentKeys
    ) {
        if (instrumentKeys == null || instrumentKeys.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(
            ", ",
            java.util.Collections.nCopies(instrumentKeys.size(), "?")
        );
        List<Object> args = new ArrayList<>(instrumentKeys.size() + 1);
        args.add(source);
        args.addAll(instrumentKeys);
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT instrument_key, candles_json FROM investiq_equity_history "
                + "WHERE source = ? AND instrument_key IN (" + placeholders + ")",
            args
        );
        Map<String, JsonNode> histories = new java.util.LinkedHashMap<>();
        for (JsonNode row : rows) {
            try {
                histories.put(
                    row.path("instrument_key").asText(),
                    objectMapper.readTree(row.path("candles_json").asText())
                );
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException(
                    "Stored equity history contains invalid JSON.",
                    exception
                );
            }
        }
        return Map.copyOf(histories);
    }

    @Override
    public List<HistoryRecord> loadHistoryRecords(
        String source,
        List<String> instrumentKeys
    ) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("A history source is required.");
        }
        List<String> keys = instrumentKeys == null
            ? List.of()
            : instrumentKeys.stream().filter(key -> key != null && !key.isBlank())
                .distinct().toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        if (keys.size() > 300) {
            throw new IllegalArgumentException(
                "A history integrity query cannot exceed 300 instrument keys."
            );
        }
        String placeholders = String.join(
            ", ",
            java.util.Collections.nCopies(keys.size(), "?")
        );
        List<Object> queryArgs = new ArrayList<>(keys.size() + 1);
        queryArgs.add(source);
        queryArgs.addAll(keys);
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT instrument_key, candles_json, bar_count, content_hash, "
                + "source_version, last_synced_date "
                + "FROM investiq_equity_history WHERE source = ? "
                + "AND instrument_key IN (" + placeholders + ") "
                + "ORDER BY instrument_key",
            queryArgs
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException(
                "Turso returned invalid history integrity rows."
            );
        }
        List<HistoryRecord> result = new ArrayList<>(rows.size());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonNode row : rows) {
            String instrumentKey = nullableText(row.path("instrument_key"));
            int barCount = row.path("bar_count").asInt(-1);
            if (instrumentKey == null || barCount < 0 || !seen.add(instrumentKey)) {
                throw new IllegalStateException(
                    "Turso returned invalid or duplicate history integrity metadata."
                );
            }
            try {
                JsonNode candles = objectMapper.readTree(row.path("candles_json").asText());
                result.add(new HistoryRecord(
                    instrumentKey,
                    candles,
                    barCount,
                    nullableText(row.path("content_hash")),
                    nullableText(row.path("source_version")),
                    nullableText(row.path("last_synced_date"))
                ));
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException(
                    "Stored equity history contains invalid JSON.",
                    exception
                );
            }
        }
        return List.copyOf(result);
    }

    @Override
    public void invalidateHistoryAttestation() {
        Instant now = Instant.now();
        ObjectNode invalidated = objectMapper.createObjectNode()
            .put("validation_status", "INVALIDATED")
            .put("running", false)
            .put("invalidated_at", timestamp(now));
        saveCheckpoint(
            MarketDataPipelineStore.HISTORY_ATTESTATION_SOURCE,
            MarketDataPipelineDataset.EQUITY_HISTORY,
            "INVALIDATED",
            invalidated,
            null,
            null
        );
    }

    @Override
    public HistorySourceSummary summarizeHistorySource(String source) {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("A history source is required.");
        }
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT COUNT(*) AS record_count, "
                + "COALESCE(SUM(json_array_length(candles_json)), 0) AS candle_count "
                + "FROM investiq_equity_history WHERE source = ?",
            List.of(source)
        );
        if (rows == null || !rows.isArray() || rows.size() != 1) {
            throw new IllegalStateException("Turso returned an invalid history source summary.");
        }
        JsonNode row = rows.get(0);
        int recordCount = row.path("record_count").asInt(-1);
        int candleCount = row.path("candle_count").asInt(-1);
        if (recordCount < 0 || candleCount < 0) {
            throw new IllegalStateException("Turso returned invalid history source counts.");
        }
        return new HistorySourceSummary(recordCount, candleCount);
    }

    @Override
    public int upsert(
        MarketDataPipelineDataset dataset,
        String source,
        List<MarketDataPipelineRecord> records
    ) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        int maxRowsForSqliteParameters = Math.max(1, 900 / columns(dataset).size());
        int effectiveBatchSize = Math.min(batchSize, maxRowsForSqliteParameters);
        int changed = 0;
        List<MarketDataPipelineRecord> batch = new ArrayList<>();
        int bytes = 0;
        for (MarketDataPipelineRecord record : records) {
            int recordBytes = record.payload().toString().getBytes(StandardCharsets.UTF_8).length;
            if (recordBytes > maxBatchBytes) {
                throw new IllegalArgumentException(
                    "A source record exceeds the configured Turso batch byte limit."
                );
            }
            if (!batch.isEmpty()
                && (batch.size() >= effectiveBatchSize
                    || bytes + recordBytes > maxBatchBytes)) {
                changed += writeBatch(dataset, source, batch);
                batch.clear();
                bytes = 0;
            }
            batch.add(record);
            bytes += recordBytes;
        }
        if (!batch.isEmpty()) {
            changed += writeBatch(dataset, source, batch);
        }
        return changed;
    }

    @Override
    public void markYahooMappingUnavailable(
        String instrumentKey,
        String reason,
        Instant catalogLastSucceededAt
    ) {
        if (instrumentKey == null || instrumentKey.isBlank()) {
            throw new IllegalArgumentException("An instrument key is required.");
        }
        String updatedAt = Instant.now().toString();
        turso.executeScheduledJobStatement(
            "UPDATE investiq_instruments SET source_payload_json = "
                + "json_set(CASE WHEN json_valid(source_payload_json) "
                + "THEN source_payload_json ELSE '{}' END, "
                + "'$.yahoo_mapping.status', 'UNAVAILABLE', "
                + "'$.yahoo_mapping.reason', ?, "
                + "'$.yahoo_mapping.updated_at', ?) "
                + "WHERE instrument_key = ?",
            List.of(reason == null ? "MISSING_AUTHORITATIVE_TICKER" : reason,
                updatedAt, instrumentKey)
        );
    }

    @Override
    public void clearYahooMappingUnavailableMarkers() {
        turso.executeScheduledJobStatement(
        "UPDATE investiq_instruments "
            + "SET source_payload_json = json_remove(source_payload_json, '$.yahoo_mapping') "
            + "WHERE json_valid(source_payload_json)",
        List.of()
        );
    }

    @Override
    public void markHistoryInsufficient(
        String instrumentKey,
        int validBarCount,
        int requiredBarCount
    ) {
        turso.executeScheduledJobStatement(
        "UPDATE investiq_instruments SET source_payload_json = "
            + "json_set(CASE WHEN json_valid(source_payload_json) "
            + "THEN source_payload_json ELSE '{}' END, "
            + "'$.history_status.status', 'INSUFFICIENT_HISTORY', "
            + "'$.history_status.valid_bar_count', ?, "
            + "'$.history_status.required_bar_count', ?, "
            + "'$.history_status.updated_at', ?) "
            + "WHERE instrument_key = ?",
        List.of(validBarCount, requiredBarCount, Instant.now().toString(), instrumentKey)
        );
    }

    @Override
    public void clearInsufficientHistoryMarkers() {
        turso.executeScheduledJobStatement(
        "UPDATE investiq_instruments "
            + "SET source_payload_json = json_remove(source_payload_json, '$.history_status') "
            + "WHERE json_valid(source_payload_json) "
            + "AND json_extract(source_payload_json, '$.history_status.status') "
            + "= 'INSUFFICIENT_HISTORY' "
            + "AND EXISTS ("
            + "SELECT 1 FROM investiq_equity_history h "
            + "WHERE h.instrument_key = investiq_instruments.instrument_key "
            + "AND h.source = 'UPSTOX' "
            + "AND h.bar_count >= 260 "
            + "AND json_array_length(h.candles_json) >= 260"
            + ")",
        List.of()
        );
    }

    @Override
    public void markProviderMappingUnavailable(String instrumentKey) {
        turso.executeScheduledJobStatement(
        "UPDATE investiq_instruments SET source_payload_json = "
            + "json_set(CASE WHEN json_valid(source_payload_json) "
            + "THEN source_payload_json ELSE '{}' END, "
            + "'$.history_status.status', 'PROVIDER_MAPPING_UNAVAILABLE', "
            + "'$.history_status.updated_at', ?) "
            + "WHERE instrument_key = ?",
        List.of(Instant.now().toString(), instrumentKey)
        );
    }

    @Override
    public void markNoHistoryAvailable(
        String instrumentKey,
        int validBarCount
    ) {
        turso.executeScheduledJobStatement(
        "UPDATE investiq_instruments SET source_payload_json = "
            + "json_set(CASE WHEN json_valid(source_payload_json) "
            + "THEN source_payload_json ELSE '{}' END, "
            + "'$.history_status.status', 'NO_HISTORY_AVAILABLE', "
            + "'$.history_status.valid_bar_count', ?, "
            + "'$.history_status.updated_at', ?) "
            + "WHERE instrument_key = ?",
        List.of(validBarCount, Instant.now().toString(), instrumentKey)
        );
    }

    @Override
    public void saveCheckpoint(
        String source,
        MarketDataPipelineDataset dataset,
        String status,
        JsonNode checkpoint,
        String sourceVersion,
        String contentHash
    ) {
        String checkpointJson = checkpoint == null ? null : checkpoint.toString();
        Instant now = Instant.now();
        turso.executeScheduledJobStatement(
            "INSERT INTO investiq_source_sync_state "
                + "(source, dataset, status, checkpoint_json, source_version, "
                + "last_attempted_at, last_succeeded_at, content_hash, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT(source, dataset) DO UPDATE SET "
                + "status = excluded.status, checkpoint_json = excluded.checkpoint_json, "
                + "source_version = CASE WHEN excluded.status = 'SUCCEEDED' "
                + "THEN excluded.source_version "
                + "ELSE investiq_source_sync_state.source_version END, "
                + "last_attempted_at = excluded.last_attempted_at, "
                + "last_succeeded_at = CASE WHEN excluded.status = 'SUCCEEDED' "
                + "THEN excluded.last_succeeded_at "
                + "ELSE investiq_source_sync_state.last_succeeded_at END, "
                + "content_hash = excluded.content_hash, updated_at = excluded.updated_at "
                + "WHERE investiq_source_sync_state.status IS NOT excluded.status "
                + "OR investiq_source_sync_state.checkpoint_json "
                + "IS NOT excluded.checkpoint_json "
                + "OR investiq_source_sync_state.source_version "
                + "IS NOT excluded.source_version "
                + "OR investiq_source_sync_state.content_hash "
                + "IS NOT excluded.content_hash "
                + "OR excluded.status = 'SUCCEEDED'",
            args(
                source,
                dataset.name(),
                status,
                checkpointJson,
                sourceVersion,
                timestamp(now),
                "SUCCEEDED".equals(status) ? timestamp(now) : null,
                contentHash,
                timestamp(now)
            )
        );
    }

    private int writeBatch(
        MarketDataPipelineDataset dataset,
        String source,
        List<MarketDataPipelineRecord> records
    ) {
        List<String> columns = columns(dataset);
        String keyColumns = keyColumns(dataset);
        String updateSet = updateColumns(dataset).stream()
            .map(column -> column + " = excluded." + column)
            .reduce((left, right) -> left + ", " + right)
            .orElseThrow();
        String rowPlaceholders = "(" + String.join(
            ", ",
            java.util.Collections.nCopies(columns.size(), "?")
        ) + ")";
        String valuesSql = String.join(
            ", ",
            java.util.Collections.nCopies(records.size(), rowPlaceholders)
        );
        String changePredicate = dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
            ? table(dataset) + ".content_hash IS NOT excluded.content_hash "
                + "OR " + table(dataset) + ".fetched_at IS NOT excluded.fetched_at "
                + "OR " + table(dataset) + ".expires_at IS NOT excluded.expires_at"
            : table(dataset) + ".content_hash IS NOT excluded.content_hash";
        String sql = "INSERT INTO " + table(dataset) + " (" + String.join(", ", columns)
            + ") VALUES " + valuesSql + " ON CONFLICT(" + keyColumns + ") DO UPDATE SET "
            + updateSet + " WHERE " + changePredicate + " RETURNING 1 AS changed";
        List<Object> values = new ArrayList<>(records.size() * columns.size());
        String now = timestamp(Instant.now());
        for (MarketDataPipelineRecord record : records) {
            values.addAll(values(dataset, source, record, now));
        }
        JsonNode rows = turso.executeScheduledJobStatement(sql, values);
        int changed = rows.isArray() ? rows.size() : 0;
        if (changed > 0) {
            invalidateAfterCommit(dataset, source);
        }
        return changed;
    }

    private void invalidateAfterCommit(
        MarketDataPipelineDataset dataset,
        String source
    ) {
        switch (dataset) {
            case INSTRUMENT_CATALOG -> {
                cache.invalidate(Kind.INSTRUMENTS, source);
                invalidateDerived();
            }
            case EQUITY_QUOTES -> {
                cache.invalidate(Kind.EQUITY_PRICES, source);
                invalidateDerived();
            }
            case EQUITY_HISTORY -> {
                cache.invalidate(Kind.EQUITY_HISTORY, source);
                cache.invalidate(Kind.TECHNICAL_INDICATORS, null);
                invalidatePublishedInputs();
            }
            case EQUITY_FUNDAMENTALS -> {
                cache.invalidate(Kind.FUNDAMENTALS, source);
                invalidatePublishedInputs();
            }
            case RESEARCH_ENRICHMENT -> {
                cache.invalidate(Kind.ENRICHMENT, source);
                invalidatePublishedInputs();
            }
            case MACRO_CONTEXT -> {
                cache.invalidate(Kind.MARKET_CONTEXT, source);
                invalidateDerived();
            }
        }
    }

    private void invalidateDerived() {
        cache.invalidate(Kind.TECHNICAL_INDICATORS, null);
        invalidatePublishedInputs();
    }

    private void invalidatePublishedInputs() {
        cache.invalidate(Kind.PUBLICATION_INPUTS, null);
        cache.invalidate(Kind.EQUITY_SUMMARIES, "INVESTIQ_JAVA");
    }

    private List<String> columns(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> List.of(
                "instrument_key", "mic", "exchange", "identity_scheme", "ticker",
                "trading_symbol", "isin", "display_name", "segment", "instrument_type",
                "is_active", "identity_source", "provider_ids_json", "source_version",
                "source_payload_json", "content_hash", "source_updated_at", "synced_at"
            );
            case EQUITY_QUOTES -> List.of(
                "instrument_key", "source", "quote_timestamp", "last_price_decimal",
                "change_pct_decimal", "volume_decimal", "quote_payload_json",
                "content_hash", "source_version", "synced_at"
            );
            case EQUITY_HISTORY -> List.of(
                "instrument_key", "source", "candles_json", "last_synced_date",
                "latest_candle_at", "bar_count", "content_hash", "source_version",
                "source_updated_at", "synced_at"
            );
            case EQUITY_FUNDAMENTALS -> List.of(
                "source", "provider_symbol", "instrument_key", "status", "last_success_at",
                "payload_json", "content_hash", "source_version", "source_updated_at",
                "record_updated_at", "synced_at"
            );
            case MACRO_CONTEXT -> List.of(
                "source", "context_key", "observed_at", "payload_json", "content_hash",
                "source_version", "source_updated_at", "synced_at"
            );
            case RESEARCH_ENRICHMENT -> List.of(
                "source", "cache_key", "instrument_key", "source_context_hash",
                "payload_json", "fetched_at", "expires_at", "content_hash",
                "source_version", "synced_at"
            );
        };
    }

    private List<String> updateColumns(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> List.of(
                "mic", "exchange", "identity_scheme", "ticker", "trading_symbol",
                "isin", "display_name", "segment", "instrument_type", "is_active",
                "identity_source", "provider_ids_json", "source_version",
                "source_payload_json", "content_hash", "source_updated_at", "synced_at"
            );
            case EQUITY_QUOTES -> List.of(
                "quote_timestamp", "last_price_decimal", "change_pct_decimal",
                "volume_decimal", "quote_payload_json", "content_hash",
                "source_version", "synced_at"
            );
            case EQUITY_HISTORY -> List.of(
                "candles_json", "last_synced_date", "latest_candle_at", "bar_count",
                "content_hash", "source_version", "source_updated_at", "synced_at"
            );
            case EQUITY_FUNDAMENTALS -> List.of(
                "instrument_key", "status", "last_success_at", "payload_json",
                "content_hash", "source_version", "source_updated_at",
                "record_updated_at", "synced_at"
            );
            case MACRO_CONTEXT -> List.of(
                "observed_at", "payload_json", "content_hash", "source_version",
                "source_updated_at", "synced_at"
            );
            case RESEARCH_ENRICHMENT -> List.of(
                "instrument_key", "source_context_hash", "payload_json", "fetched_at",
                "expires_at", "content_hash", "source_version", "synced_at"
            );
        };
    }

    private String keyColumns(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> "instrument_key";
            case EQUITY_QUOTES, EQUITY_HISTORY -> "instrument_key, source";
            case EQUITY_FUNDAMENTALS -> "source, provider_symbol";
            case MACRO_CONTEXT -> "source, context_key";
            case RESEARCH_ENRICHMENT -> "source, cache_key";
        };
    }

    private String table(MarketDataPipelineDataset dataset) {
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> "investiq_instruments";
            case EQUITY_QUOTES -> "investiq_equity_prices";
            case EQUITY_HISTORY -> "investiq_equity_history";
            case EQUITY_FUNDAMENTALS -> "investiq_equity_fundamentals";
            case MACRO_CONTEXT -> "investiq_market_context";
            case RESEARCH_ENRICHMENT -> "investiq_equity_enrichment";
        };
    }

    private List<Object> values(
        MarketDataPipelineDataset dataset,
        String source,
        MarketDataPipelineRecord record,
        String now
    ) {
        String payload = record.payload().toString();
        String hash = contentHash(record.payload());
        String observed = record.observedAt() == null ? now : timestamp(record.observedAt());
        String sourceVersion = record.sourceVersion();
        return switch (dataset) {
            case INSTRUMENT_CATALOG -> {
                String segment = text(record.payload(), "segment");
                String isin = text(record.payload(), "isin");
                String identitySource = first(
                    text(record.payload(), "investiq_identity_source"),
                    source
                );
                var providerIds = objectMapper.createObjectNode();
                if (identitySource.equals("BSE_LISTING")) {
                    providerIds.put("bse_scrip_code", text(record.payload(), "exchange_token"));
                } else {
                    providerIds.put("upstox_instrument_key", record.key());
                    String exchangeToken = text(record.payload(), "exchange_token");
                    if (exchangeToken != null) {
                        providerIds.put("exchange_token", exchangeToken);
                    }
                }
                yield args(
                    record.key(), record.mic(), record.exchange(),
                    isin == null ? "MIC_PROVIDER_KEY" : "MIC_ISIN",
                    record.ticker(), text(record.payload(), "trading_symbol"), isin,
                    first(text(record.payload(), "name"), record.ticker()), segment,
                    text(record.payload(), "instrument_type"), 1, identitySource,
                    providerIds.toString(),
                    sourceVersion, payload, hash, observed, now
                );
            }
            case EQUITY_QUOTES -> args(
                record.instrumentKey(), source, observed,
                decimal(record.payload(), "last_price"),
                first(text(record.payload(), "change_pct"), text(record.payload(), "change_percent")),
                decimal(record.payload(), "volume"), payload, hash, sourceVersion, now
            );
            case EQUITY_HISTORY -> args(
                record.instrumentKey(), source, payload,
                latestDate(record.payload()), latestTimestamp(record.payload()),
                record.payload().size(), hash, sourceVersion, observed, now
            );
            case EQUITY_FUNDAMENTALS -> args(
                source, record.key(), record.instrumentKey(),
                text(record.payload(), "status"), observed, payload, hash,
                sourceVersion, observed, now, now
            );
            case MACRO_CONTEXT -> args(
                source, record.key(), observed, payload, hash, sourceVersion, observed, now
            );
            case RESEARCH_ENRICHMENT -> args(
                source, record.key(), record.instrumentKey(), "",
                payload, observed, record.expiresAt() == null
                    ? null : timestamp(record.expiresAt()),
                hash, sourceVersion, now
            );
        };
    }

    private String latestDate(JsonNode candles) {
        if (!candles.isArray() || candles.isEmpty()) {
            return null;
        }
        JsonNode last = candles.get(candles.size() - 1);
        return first(text(last, "trade_date"), text(last, "date"));
    }

    private String latestTimestamp(JsonNode candles) {
        if (!candles.isArray() || candles.isEmpty()) {
            return null;
        }
        JsonNode last = candles.get(candles.size() - 1);
        return first(
            text(last, "timestamp"),
            first(text(last, "date"), text(last, "trade_date"))
        );
    }

    private String decimal(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private String first(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private String timestamp(Instant instant) {
        return instant.toString();
    }

    private String contentHash(JsonNode payload) {
        return MarketDataContentHash.sha256(payload, objectMapper);
    }

    private List<Object> args(Object... values) {
        return java.util.Arrays.asList(values);
    }
}
