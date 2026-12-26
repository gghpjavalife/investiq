package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

@Service
public class LegacyGghpMigrationService {
    private static final DateTimeFormatter LEASE_TIMESTAMP =
        DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'")
            .withZone(ZoneOffset.UTC);
    private static final String MIGRATION_SOURCE = "LEGACY_GGHP_MIGRATION";
    private static final String LEGACY_SOURCE = "LEGACY_GGHP";
    private static final String LEGACY_SCANNER_SOURCE = "LEGACY_GGHP_SCANNER";
    private static final String LEGACY_FUNDAMENTALS_SOURCE =
        "LEGACY_GGHP_YAHOOQUERY";
    private static final String LEGACY_HISTORY_SOURCE = "LEGACY_GGHP_UPSTOX";
    private static final String LEGACY_ENRICHMENT_SOURCE =
        "LEGACY_GGHP_COMPOSITE";
    private static final String LEGACY_CALCULATION_VERSION = "LEGACY_IMPORT_V1";
    private static final String LEGACY_CONFIGURATION_HASH = "LEGACY_GGHP_V1";
    private static final String LEGACY_JOB_IDEMPOTENCY_KEY = "legacy-current-state";
    private static final String LEGACY_LEASE_PREFIX = "LEGACY_GGHP|";
    private static final String INITIAL_FINGERPRINT = "0".repeat(64);
    private static final String V001_SCHEMA_RESOURCE =
        "db/turso-migration/V001__investiq_market_data.sql";
    private static final String V001_SCHEMA_CHECKSUM =
        "c7aaaaa0e63dc4fc19db89c6f51e05622b0dc1b100620a0a7427ae11791bf3e6";
    private static final Set<String> MIGRATION_TIMESTAMP_COLUMNS =
        Set.of("synced_at", "updated_at");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern CREATE_SCHEMA_OBJECT = Pattern.compile(
        "(?is)^CREATE\\s+(TABLE|INDEX)\\s+IF\\s+NOT\\s+EXISTS\\s+"
            + "([A-Za-z_][A-Za-z0-9_]*)\\b.*$"
    );
    private static final Pattern JWT = Pattern.compile(
        "(?i)(?:bearer\\s+)?eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\."
            + "[A-Za-z0-9_-]{10,}"
    );
    private static final Set<String> DESTINATION_TABLES = Set.of(
        "investiq_schema_migrations",
        "investiq_instruments",
        "investiq_universe_snapshots",
        "investiq_equity_prices",
        "investiq_equity_history",
        "investiq_equity_fundamentals",
        "investiq_equity_enrichment",
        "investiq_market_context",
        "investiq_equity_publications",
        "investiq_equity_publication_pointer",
        "investiq_equity_decisions",
        "investiq_equity_summary",
        "investiq_ai_theses",
        "investiq_source_sync_state",
        "investiq_job_executions",
        "investiq_job_leases",
        "investiq_migration_tombstones"
    );
    private static final Set<String> DESTINATION_INDEXES = Set.of(
        "idx_investiq_instruments_isin",
        "idx_investiq_instruments_market_active",
        "idx_investiq_fundamentals_instrument",
        "idx_investiq_fundamentals_retry",
        "idx_investiq_enrichment_instrument",
        "idx_investiq_publication_time",
        "idx_investiq_summary_listing",
        "idx_investiq_summary_publication_listing",
        "idx_investiq_theses_instrument",
        "idx_investiq_job_executions_job_time"
    );
    private static final List<LegacyGghpTable> MIGRATION_ORDER = List.of(
        LegacyGghpTable.UNIVERSE,
        LegacyGghpTable.SCANNER_META,
        LegacyGghpTable.ENRICHMENT,
        LegacyGghpTable.FUNDAMENTALS,
        LegacyGghpTable.HISTORY,
        LegacyGghpTable.LEASES,
        LegacyGghpTable.THESES,
        LegacyGghpTable.SCANNER_FEATURES,
        LegacyGghpTable.PIPELINE_JOBS
    );
    private static final List<String> DESTINATION_WRITE_ORDER = List.of(
        "investiq_instruments",
        "investiq_universe_snapshots",
        "investiq_market_context",
        "investiq_equity_prices",
        "investiq_equity_history",
        "investiq_equity_fundamentals",
        "investiq_equity_enrichment",
        "investiq_equity_publications",
        "investiq_equity_decisions",
        "investiq_equity_summary",
        "investiq_ai_theses",
        "investiq_job_leases",
        "investiq_job_executions"
    );

    private final MigrationSqlClient sqlClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final LegacyMigrationProperties properties;
    private final JobExecutionRepository leaseRepository;
    private final String executionStore;
    private final boolean localProfile;

    @Autowired
    public LegacyGghpMigrationService(
        MigrationSqlClient sqlClient,
        ObjectMapper objectMapper,
        Clock clock,
        LegacyMigrationProperties properties,
        JobExecutionRepository leaseRepository,
        @Value("${investiq.scheduling.execution-store:memory}") String executionStore,
        Environment environment
    ) {
        this(
            sqlClient,
            objectMapper,
            clock,
            properties,
            leaseRepository,
            executionStore,
            environment.acceptsProfiles(Profiles.of("local"))
        );
    }

    public LegacyGghpMigrationService(
        MigrationSqlClient sqlClient,
        ObjectMapper objectMapper,
        Clock clock,
        LegacyMigrationProperties properties
    ) {
        this(
            sqlClient,
            objectMapper,
            clock,
            properties,
            new InMemoryJobExecutionRepository(),
            "memory",
            true
        );
    }

    LegacyGghpMigrationService(
        MigrationSqlClient sqlClient,
        ObjectMapper objectMapper,
        Clock clock,
        LegacyMigrationProperties properties,
        JobExecutionRepository leaseRepository
    ) {
        this(
            sqlClient,
            objectMapper,
            clock,
            properties,
            leaseRepository,
            "memory",
            true
        );
    }

    private LegacyGghpMigrationService(
        MigrationSqlClient sqlClient,
        ObjectMapper objectMapper,
        Clock clock,
        LegacyMigrationProperties properties,
        JobExecutionRepository leaseRepository,
        String executionStore,
        boolean localProfile
    ) {
        this.sqlClient = sqlClient;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.properties = properties;
        this.leaseRepository = leaseRepository;
        this.executionStore = executionStore;
        this.localProfile = localProfile;
    }

    public LegacyMigrationReport run(LegacyMigrationProperties.Mode mode) {
        if (!properties.isEnabled()) {
            return report(mode, "BLOCKED", List.of());
        }
        if (mode == null || !safeMigrationId(properties.getMigrationId())) {
            return report(mode, "BLOCKED", List.of());
        }

        String leaseOwner = UUID.randomUUID().toString();
        DurableJobLease lease = DurableJobLease.tryAcquire(
            leaseRepository,
            clock,
            JobExecutionCoordinator.LEGACY_DATA_MIGRATION_JOB_KEY,
            leaseOwner,
            Duration.ofHours(1),
            Duration.ofMinutes(15),
            Thread.currentThread()
        ).orElseThrow(() -> new IllegalStateException(
            "Legacy data migration is blocked by an active reconciliation or migration."
        ));
        try (lease) {
            lease.assertOwned();
            LegacyMigrationReport result = runUnderLease(mode, leaseOwner);
            lease.assertOwned();
            return result;
        }
    }

    private LegacyMigrationReport runUnderLease(
        LegacyMigrationProperties.Mode mode,
        String executionId
    ) {
        List<LegacyMigrationReport.TableResult> tableResults = new ArrayList<>();
        Map<LegacyGghpTable, TableSchema> schemas = new LinkedHashMap<>();
        try {
            Set<String> sourceTables = discoverSourceTables();
            for (String sourceTable : sourceTables) {
                if (!isKnownSourceTable(sourceTable)) {
                    throw new MigrationFailure(
                        null,
                        "UNMAPPED_SOURCE_TABLE",
                        "An unmapped legacy table prevents a lossless migration."
                    );
                }
            }
            for (LegacyGghpTable table : MIGRATION_ORDER) {
                if (sourceTables.contains(table.tableName())) {
                    schemas.put(table, inspectSourceSchema(table));
                } else {
                    tableResults.add(result(table, "NOT_PRESENT", 0, 0, 0, null, null));
                }
            }
            if (mode != LegacyMigrationProperties.Mode.DRY_RUN) {
                inspectDestinationSchema();
            }

            Map<String, ActivePublication> activePublications =
                loadActivePublications(
                    schemas.containsKey(LegacyGghpTable.SCANNER_META),
                    schemas.get(LegacyGghpTable.SCANNER_META)
                );
            if (mode != LegacyMigrationProperties.Mode.DRY_RUN) {
                verifyExistingLegacyPublicationPointers(activePublications);
            }

            if (mode == LegacyMigrationProperties.Mode.DRY_RUN) {
                for (LegacyGghpTable table : MIGRATION_ORDER) {
                    TableSchema schema = schemas.get(table);
                    if (schema == null) {
                        continue;
                    }
                    PassResult pass = processPass(
                        table,
                        schema,
                        "dry-run",
                        null,
                        mode,
                        activePublications
                    );
                    tableResults.add(result(
                        table,
                        "DRY_RUN",
                        pass.rowsRead(),
                        0,
                        0,
                        pass.fingerprint(),
                        null
                    ));
                }
                return report(mode, "DRY_RUN", tableResults);
            }

            if (mode == LegacyMigrationProperties.Mode.VALIDATE_ONLY) {
                for (LegacyGghpTable table : MIGRATION_ORDER) {
                    TableSchema schema = schemas.get(table);
                    if (schema == null) {
                        continue;
                    }
                    PassResult pass = processPass(
                        table,
                        schema,
                        "validate-only",
                        null,
                        mode,
                        activePublications
                    );
                    long tombstones = detectTombstones(table, false);
                    tableResults.add(result(
                        table,
                        tombstones == 0 ? "VALIDATED" : "TOMBSTONES_REVIEW_REQUIRED",
                        pass.rowsRead(),
                        pass.rowsVerified(),
                        tombstones,
                        pass.fingerprint(),
                        tombstones == 0 ? null : "SOURCE_DELETIONS_DETECTED"
                    ));
                }
                boolean hasTombstones = tableResults.stream()
                    .anyMatch(item -> item.tombstonesDetected() > 0);
                return report(
                    mode,
                    hasTombstones ? "VALIDATED_WITH_TOMBSTONES" : "VALIDATED",
                    tableResults
                );
            }

            saveExecution(executionId, "RUNNING", null, 0);
            long rowsRead = 0;
            Map<LegacyGghpTable, TableTotals> totals = new HashMap<>();
            try {
                for (String phase : List.of("base", "catchup")) {
                    for (LegacyGghpTable table : MIGRATION_ORDER) {
                        TableSchema schema = schemas.get(table);
                        if (schema == null) {
                            continue;
                        }
                        PassResult pass = processPass(
                            table,
                            schema,
                            phase,
                            executionId,
                            mode,
                            activePublications
                        );
                        rowsRead += pass.rowsRead();
                        totals.computeIfAbsent(table, ignored -> new TableTotals())
                            .add(pass);
                    }
                }
                for (LegacyGghpTable table : MIGRATION_ORDER) {
                    if (schemas.containsKey(table)) {
                        long tombstones = detectTombstones(table, true);
                        totals.computeIfAbsent(table, ignored -> new TableTotals())
                            .tombstonesDetected = tombstones;
                    }
                }
                initializeLegacyPublicationPointers(activePublications, schemas);
                saveExecution(executionId, "SUCCEEDED", null, rowsRead);
            } catch (RuntimeException failure) {
                saveExecution(executionId, "FAILED", safeFailureCode(failure), rowsRead);
                throw failure;
            }

            for (LegacyGghpTable table : MIGRATION_ORDER) {
                TableSchema schema = schemas.get(table);
                if (schema == null) {
                    continue;
                }
                TableTotals total = totals.getOrDefault(table, new TableTotals());
                tableResults.add(result(
                    table,
                    "MIGRATED_AND_BATCH_VERIFIED",
                    total.rowsRead,
                    total.rowsVerified,
                    total.tombstonesDetected,
                    total.fingerprint,
                    total.tombstonesDetected == 0
                        ? null
                        : "SOURCE_DELETIONS_TOMBSTONED"
                ));
            }
            return report(mode, "SUCCEEDED", tableResults);
        } catch (RuntimeException failure) {
            String code = safeFailureCode(failure);
            String tableName = failure instanceof MigrationFailure migrationFailure
                ? migrationFailure.tableName()
                : null;
            if (tableName != null) {
                tableResults.add(new LegacyMigrationReport.TableResult(
                    tableName,
                    "FAILED",
                    0,
                    0,
                    0,
                    null,
                    code
                ));
            }
            return report(mode, "BLOCKED", tableResults);
        }
    }

    private PassResult processPass(
        LegacyGghpTable table,
        TableSchema schema,
        String phase,
        String executionId,
        LegacyMigrationProperties.Mode mode,
        Map<String, ActivePublication> activePublications
    ) {
        boolean writesEnabled = mode == LegacyMigrationProperties.Mode.RESUME;
        String dataset = "legacy-migration:" + phase + ":" + table.tableName();
        Checkpoint checkpoint = writesEnabled
            ? readCheckpoint(dataset, schema.fingerprint(), phase)
            : Checkpoint.empty(schema.fingerprint());
        if (checkpoint.complete()) {
            return new PassResult(
                0,
                0,
                checkpoint.fingerprint(),
                checkpoint.processedRows()
            );
        }

        long rowsRead = 0;
        long rowsVerified = 0;
        String fingerprint = checkpoint.fingerprint();
        ObjectNode lastKey = checkpoint.lastKey();
        Map<String, Long> publicationCounts = new HashMap<>(checkpoint.publicationCounts());
        if (table == LegacyGghpTable.SCANNER_FEATURES && publicationCounts.isEmpty()) {
            for (Map.Entry<String, ActivePublication> entry : activePublications.entrySet()) {
                publicationCounts.put(
                    entry.getKey() + "\u0000" + entry.getValue().publicationId(),
                    0L
                );
            }
        }

        try {
            while (true) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new MigrationFailure(
                        table.tableName(),
                        "CANCELLED",
                        "Migration cancelled after the last durable batch checkpoint."
                    );
                }
                JsonNode rows = readSourceBatch(table, schema, lastKey);
                if (!rows.isArray()) {
                    throw new MigrationFailure(
                        table.tableName(),
                        "INVALID_SOURCE_RESULT",
                        "The legacy source returned an invalid result shape."
                    );
                }
                if (rows.isEmpty()) {
                    if (writesEnabled) {
                        if (table == LegacyGghpTable.SCANNER_FEATURES) {
                            finalizeHistoricalPublicationCounts(
                                publicationCounts,
                                activePublications
                            );
                        }
                        saveCheckpoint(
                            dataset,
                            "SUCCEEDED",
                            checkpoint(schema.fingerprint(), lastKey, fingerprint,
                                checkpoint.processedRows() + rowsRead, publicationCounts, true),
                            schema.fingerprint(),
                            null
                        );
                    }
                    return new PassResult(
                        rowsRead,
                        rowsVerified,
                        fingerprint,
                        checkpoint.processedRows() + rowsRead
                    );
                }

                List<TargetRecord> records = new ArrayList<>();
                String pageFingerprint = fingerprint;
                Map<String, Long> pagePublicationCounts =
                    new HashMap<>(publicationCounts);
                ObjectNode pageLastKey = lastKey;
                for (JsonNode row : rows) {
                    ensureSafeLegacyValues(row, table);
                    ObjectNode rowKey = sourceKey(table, row);
                    if (lastKey != null && compareKeys(table.primaryKey(), rowKey, lastKey) <= 0) {
                        throw new MigrationFailure(
                            table.tableName(),
                            "SOURCE_ORDER_VIOLATION",
                            "Legacy primary-key ordering was not strictly increasing."
                        );
                    }
                    pageFingerprint = rollFingerprint(
                        pageFingerprint,
                        sourceRowHash(table, schema, row)
                    );
                    records.addAll(mapRow(
                        table,
                        row,
                        schema,
                        pagePublicationCounts,
                        activePublications
                    ));
                    pageLastKey = rowKey;
                }

                List<List<TargetRecord>> groups = groupAndDedupe(records);
                for (List<TargetRecord> group : groups) {
                    if (writesEnabled) {
                        writeRecordBatches(group);
                    }
                    if (mode != LegacyMigrationProperties.Mode.DRY_RUN) {
                        rowsVerified += verifyRecordBatches(group, table.tableName());
                    }
                }

                lastKey = pageLastKey;
                fingerprint = pageFingerprint;
                publicationCounts = pagePublicationCounts;
                rowsRead += rows.size();
                if (writesEnabled) {
                    saveCheckpoint(
                        dataset,
                        "RUNNING",
                        checkpoint(
                            schema.fingerprint(),
                            lastKey,
                            fingerprint,
                            checkpoint.processedRows() + rowsRead,
                            publicationCounts,
                            false
                        ),
                        schema.fingerprint(),
                        null
                    );
                }
            }
        } catch (RuntimeException failure) {
            if (writesEnabled) {
                try {
                    saveCheckpoint(
                        dataset,
                        "FAILED",
                        checkpoint(
                            schema.fingerprint(),
                            lastKey,
                            fingerprint,
                            checkpoint.processedRows() + rowsRead,
                            publicationCounts,
                            false
                        ),
                        schema.fingerprint(),
                        safeFailureCode(failure)
                    );
                } catch (RuntimeException checkpointFailure) {
                    failure.addSuppressed(checkpointFailure);
                }
            }
            if (failure instanceof MigrationFailure) {
                throw failure;
            }
            throw new MigrationFailure(
                table.tableName(),
                safeFailureCode(failure),
                "Migration stopped before advancing the current batch checkpoint."
            );
        }
    }

    private JsonNode readSourceBatch(
        LegacyGghpTable table,
        TableSchema schema,
        ObjectNode lastKey
    ) {
        List<String> projection = table.allowedColumns().stream()
            .sorted()
            .toList();
        List<String> selected = new ArrayList<>();
        List<Object> arguments = new ArrayList<>();
        for (String column : projection) {
            if (schema.columns().contains(column)) {
                String quoted = identifier(column);
                String type = schema.columnTypes().getOrDefault(column, "")
                    .toUpperCase(Locale.ROOT);
                if (type.contains("TEXT") || type.contains("CHAR")
                    || type.contains("CLOB") || type.contains("BLOB")) {
                    selected.add(quoted);
                } else {
                    selected.add("CAST(" + quoted + " AS TEXT) AS " + quoted);
                }
            } else {
                selected.add("NULL AS " + identifier(column));
            }
        }
        StringBuilder sql = new StringBuilder("SELECT ")
            .append(String.join(", ", selected))
            .append(" FROM ").append(identifier(table.tableName()));
        if (lastKey != null) {
            List<String> conditions = new ArrayList<>();
            for (int index = 0; index < table.primaryKey().size(); index++) {
                List<String> clause = new ArrayList<>();
                for (int equalIndex = 0; equalIndex < index; equalIndex++) {
                    String keyColumn = table.primaryKey().get(equalIndex);
                    clause.add(identifier(keyColumn) + " = ?");
                    arguments.add(lastKey.path(keyColumn).asText());
                }
                String currentKey = table.primaryKey().get(index);
                clause.add(identifier(currentKey) + " > ?");
                arguments.add(lastKey.path(currentKey).asText());
                conditions.add("(" + String.join(" AND ", clause) + ")");
            }
            sql.append(" WHERE ").append(String.join(" OR ", conditions));
        }
        sql.append(" ORDER BY ")
            .append(table.primaryKey().stream().map(LegacyGghpMigrationService::identifier)
                .reduce((first, second) -> first + ", " + second).orElseThrow())
            .append(" LIMIT ?");
        arguments.add(properties.getBatchSize());
        return sqlClient.execute(sql.toString(), arguments);
    }

    private List<TargetRecord> mapRow(
        LegacyGghpTable table,
        JsonNode row,
        TableSchema schema,
        Map<String, Long> publicationCounts,
        Map<String, ActivePublication> activePublications
    ) {
        String sourceHash = sourceRowHash(table, schema, row);
        return switch (table) {
            case UNIVERSE -> mapUniverse(row, sourceHash);
            case ENRICHMENT -> mapEnrichment(row, sourceHash);
            case FUNDAMENTALS -> mapFundamentals(row, sourceHash);
            case HISTORY -> mapHistory(row, sourceHash);
            case LEASES -> mapLease(row, sourceHash);
            case THESES -> mapThesis(row, sourceHash);
            case SCANNER_META -> mapScannerMeta(row, sourceHash, activePublications);
            case SCANNER_FEATURES -> mapScannerFeature(
                row, sourceHash, publicationCounts, activePublications
            );
            case PIPELINE_JOBS -> mapPipelineJob(row, sourceHash);
        };
    }

    private List<TargetRecord> mapUniverse(JsonNode row, String sourceHash) {
        String payload = requiredText(row, "universe_snapshot_json", "INVALID_UNIVERSE_JSON");
        JsonNode snapshot = parseJson(payload, "equity_universe", "INVALID_UNIVERSE_JSON");
        if (!snapshot.isObject() && !snapshot.isArray()) {
            throw failure("equity_universe", "INVALID_UNIVERSE_JSON");
        }
        String sourceKey = requiredText(row, "selection_key", "MISSING_SOURCE_KEY");
        String syncedAt = now();
        List<TargetRecord> records = new ArrayList<>();
        ObjectNode snapshotRecord = object(
            "universe_key", sourceKey,
            "source", LEGACY_SOURCE,
            "source_version", null,
            "payload_json", payload,
            "content_hash", sourceHash,
            "source_updated_at", text(row, "updated_at"),
            "synced_at", syncedAt
        );
        records.add(target(
            "investiq_universe_snapshots",
            List.of("universe_key", "source"),
            snapshotRecord,
            false,
            true
        ));

        JsonNode universe = snapshot.isArray() ? snapshot : snapshot.path("universe");
        if (universe.isArray()) {
            for (JsonNode listing : universe) {
                if (!listing.isObject()) {
                    throw failure("equity_universe", "UNMAPPABLE_INSTRUMENT");
                }
                String instrumentId = firstText(listing, "instrument_key", "key");
                String ticker = firstText(listing, "trading_symbol", "ticker", "symbol");
                String exchange = firstText(listing, "exchange", "segment");
                records.add(instrumentRecord(
                    instrumentId,
                    ticker,
                    exchange,
                    firstText(listing, "name", "display_name"),
                    firstText(listing, "trading_symbol"),
                    firstText(listing, "isin"),
                    firstText(listing, "segment"),
                    firstText(listing, "instrument_type"),
                    listing.toString(),
                    text(row, "updated_at"),
                    sha256(listing.toString()),
                    true
                ));
            }
        }
        return records;
    }

    private List<TargetRecord> mapEnrichment(JsonNode row, String sourceHash) {
        String key = requiredText(row, "enrichment_key", "MISSING_SOURCE_KEY");
        String payload = requiredText(row, "enrichment_json", "MISSING_ENRICHMENT_JSON");
        parseJson(payload, "equity_stock_enrichment", "INVALID_ENRICHMENT_JSON");
        ObjectNode value = object(
            "source", LEGACY_ENRICHMENT_SOURCE,
            "cache_key", key,
            "instrument_key", null,
            "source_context_hash", sha256(key),
            "payload_json", payload,
            "fetched_at", text(row, "fetched_at"),
            "expires_at", null,
            "content_hash", sourceHash,
            "source_version", null,
            "synced_at", now()
        );
        return List.of(target(
            "investiq_equity_enrichment",
            List.of("source", "cache_key"),
            value,
            false,
            true
        ));
    }

    private List<TargetRecord> mapFundamentals(JsonNode row, String sourceHash) {
        String symbol = requiredText(row, "symbol", "MISSING_SOURCE_KEY");
        String providerInstrument = text(row, "instrument_key");
        List<TargetRecord> records = new ArrayList<>();
        String instrumentKey = null;
        if (providerInstrument != null && !providerInstrument.isBlank()) {
            TargetRecord instrument = instrumentRecord(
                providerInstrument,
                symbol,
                null,
                symbol,
                symbol,
                null,
                null,
                null,
                "{}",
                text(row, "updated_at"),
                sha256("legacy-instrument|" + providerInstrument),
                false
            );
            instrumentKey = text(instrument.values(), "instrument_key");
            records.add(instrument);
        }
        String dataJson = text(row, "data_json");
        if (dataJson != null) {
            parseJson(dataJson, "equity_fundamentals", "INVALID_FUNDAMENTALS_JSON");
        }
        ObjectNode value = object(
            "source", LEGACY_FUNDAMENTALS_SOURCE,
            "provider_symbol", symbol,
            "instrument_key", instrumentKey,
            "status", text(row, "status"),
            "attempts", integerNullable(row, "attempts"),
            "retry_after", text(row, "retry_after"),
            "last_success_at", text(row, "last_updated"),
            "lease_until", text(row, "lease_until"),
            "lease_owner", text(row, "lease_owner"),
            "error", text(row, "error"),
            "payload_json", dataJson,
            "content_hash", sourceHash,
            "source_version", null,
            "source_updated_at", text(row, "last_updated"),
            "record_updated_at", text(row, "updated_at"),
            "synced_at", now()
        );
        records.add(target(
            "investiq_equity_fundamentals",
            List.of("source", "provider_symbol"),
            value,
            false,
            true
        ));
        return records;
    }

    private List<TargetRecord> mapHistory(JsonNode row, String sourceHash) {
        String providerInstrument = requiredText(row, "instrument_key", "MISSING_SOURCE_KEY");
        String candles = requiredText(row, "candles_json", "MISSING_CANDLES");
        JsonNode candleArray = parseJson(candles, "daily_equity_history", "INVALID_CANDLES_JSON");
        if (!candleArray.isArray()) {
            throw failure("daily_equity_history", "INVALID_CANDLES_JSON");
        }
        int barCount = requiredInteger(
            row,
            "daily_equity_history",
            "bar_count",
            "MISSING_HISTORY_BAR_COUNT"
        );
        if (barCount != candleArray.size()) {
            throw failure("daily_equity_history", "HISTORY_CANDLE_COUNT_MISMATCH");
        }
        List<TargetRecord> records = new ArrayList<>();
        TargetRecord instrument = instrumentRecord(
            providerInstrument,
            tickerFromProviderKey(providerInstrument),
            null,
            tickerFromProviderKey(providerInstrument),
            tickerFromProviderKey(providerInstrument),
            null,
            null,
            null,
            "{}",
            text(row, "updated_at"),
            sha256("legacy-instrument|" + providerInstrument),
            false
        );
        String key = text(instrument.values(), "instrument_key");
        records.add(instrument);
        ObjectNode history = object(
            "instrument_key", key,
            "source", LEGACY_HISTORY_SOURCE,
            "candles_json", candles,
            "last_synced_date", text(row, "last_synced_date"),
            "latest_candle_at", lastCandleTimestamp(candleArray),
            "bar_count", barCount,
            "content_hash", sourceHash,
            "source_version", null,
            "source_updated_at", text(row, "updated_at"),
            "synced_at", now()
        );
        records.add(target(
            "investiq_equity_history",
            List.of("instrument_key", "source"),
            history,
            false,
            true
        ));
        return records;
    }

    private List<TargetRecord> mapLease(JsonNode row, String sourceHash) {
        String sourceKey = requiredText(row, "lease_key", "MISSING_SOURCE_KEY");
        ObjectNode lease = object(
            "lease_key", LEGACY_LEASE_PREFIX + sourceKey,
            "owner", requiredText(row, "owner", "MISSING_LEASE_OWNER"),
            "lease_token_hash", null,
            "expires_at", requiredText(row, "expires_at", "MISSING_LEASE_EXPIRY"),
            "updated_at", now(),
            "content_hash", sourceHash
        );
        return List.of(target(
            "investiq_job_leases",
            List.of("lease_key"),
            lease,
            false,
            true
        ));
    }

    private List<TargetRecord> mapThesis(JsonNode row, String sourceHash) {
        String thesisKey = requiredText(row, "thesis_key", "MISSING_SOURCE_KEY");
        String providerInstrument = requiredText(
            row, "instrument_key", "MISSING_THESIS_INSTRUMENT"
        );
        String thesisJson = requiredText(row, "thesis_json", "MISSING_THESIS_JSON");
        parseJson(thesisJson, "equity_ai_theses", "INVALID_THESIS_JSON");
        TargetRecord instrument = instrumentRecord(
            providerInstrument,
            tickerFromProviderKey(providerInstrument),
            null,
            tickerFromProviderKey(providerInstrument),
            tickerFromProviderKey(providerInstrument),
            null,
            null,
            null,
            "{}",
            text(row, "created_at"),
            sha256("legacy-instrument|" + providerInstrument),
            false
        );
        ObjectNode thesis = object(
            "source", LEGACY_SOURCE,
            "thesis_key", thesisKey,
            "legacy_source_key", thesisKey,
            "instrument_key", text(instrument.values(), "instrument_key"),
            "thesis_json", thesisJson,
            "content_hash", sourceHash,
            "source_version", null,
            "created_at", requiredText(row, "created_at", "MISSING_THESIS_TIMESTAMP"),
            "synced_at", now()
        );
        return List.of(
            instrument,
            target(
                "investiq_ai_theses",
                List.of("source", "thesis_key"),
                thesis,
                false,
                true
            )
        );
    }

    private List<TargetRecord> mapScannerMeta(
        JsonNode row,
        String sourceHash,
        Map<String, ActivePublication> activePublications
    ) {
        String universe = requiredText(row, "universe_key", "MISSING_SOURCE_KEY");
        String batchId = requiredText(row, "active_batch_id", "MISSING_ACTIVE_BATCH");
        String publishedAt = requiredText(row, "published_at_ist", "MISSING_PUBLICATION_TIME");
        String stats = requiredText(row, "stats_json", "MISSING_PUBLICATION_STATS");
        parseJson(stats, "equity_scanner_meta", "INVALID_PUBLICATION_STATS");
        long total = requiredLong(
            row, "equity_scanner_meta", "total_symbols", "MISSING_PUBLICATION_COUNT"
        );
        activePublications.put(
            universe,
            new ActivePublication(batchId, publishedAt, total, stats, sourceHash)
        );
        String beforeSql =
            "UPDATE investiq_equity_publications SET is_active = 0 "
                + "WHERE universe_key = ? AND is_active = 1 AND publication_id <> ?";
        ObjectNode publication = object(
            "universe_key", universe,
            "publication_id", batchId,
            "source", LEGACY_SCANNER_SOURCE,
            "published_at", publishedAt,
            "total_symbols", total,
            "stats_json", stats,
            "is_active", 1,
            "content_hash", sourceHash,
            "source_version", null,
            "synced_at", now()
        );
        return List.of(target(
            "investiq_equity_publications",
            List.of("universe_key", "publication_id"),
            publication,
            false,
            true,
            beforeSql,
            List.of(universe, batchId)
        ));
    }

    private List<TargetRecord> mapScannerFeature(
        JsonNode row,
        String sourceHash,
        Map<String, Long> publicationCounts,
        Map<String, ActivePublication> activePublications
    ) {
        String universe = requiredText(row, "universe_key", "MISSING_SCANNER_UNIVERSE");
        String batchId = requiredText(row, "batch_id", "MISSING_SCANNER_BATCH");
        String providerInstrument = requiredText(
            row, "instrument_key", "MISSING_SCANNER_INSTRUMENT"
        );
        String ticker = requiredText(row, "ticker", "MISSING_SCANNER_TICKER");
        String exchange = text(row, "exchange");
        String payload = requiredText(row, "row_payload_json", "MISSING_SCANNER_PAYLOAD");
        JsonNode payloadNode = parseJson(
            payload, "equity_scanner_features", "INVALID_SCANNER_PAYLOAD"
        );
        if (!payloadNode.isObject()) {
            throw failure("equity_scanner_features", "INVALID_SCANNER_PAYLOAD");
        }
        String updatedAt = requiredText(row, "updated_at", "MISSING_SCANNER_TIMESTAMP");
        TargetRecord instrument = instrumentRecord(
            providerInstrument,
            ticker,
            exchange,
            firstText(payloadNode, "company_name", "name", "display_name"),
            firstText(payloadNode, "trading_symbol"),
            firstText(payloadNode, "isin"),
            text(row, "exchange"),
            null,
            "{}",
            updatedAt,
            sha256("legacy-instrument|" + providerInstrument),
            false
        );
        String canonicalKey = text(instrument.values(), "instrument_key");
        ActivePublication active = activePublications.get(universe);
        boolean isActive = active != null && active.publicationId().equals(batchId);
        List<TargetRecord> records = new ArrayList<>();
        records.add(instrument);
        String countKey = universe + "\u0000" + batchId;
        publicationCounts.merge(countKey, 1L, Long::sum);
        if (!isActive) {
            ObjectNode publication = object(
                "universe_key", universe,
                "publication_id", batchId,
                "source", LEGACY_SCANNER_SOURCE,
                "published_at", updatedAt,
                "total_symbols", 0,
                "stats_json", "{}",
                "is_active", 0,
                "content_hash", sha256(universe + "|" + batchId + "|pending"),
                "source_version", null,
                "synced_at", now()
            );
            records.add(target(
                "investiq_equity_publications",
                List.of("universe_key", "publication_id"),
                publication,
                true,
                false
            ));
        }

        ObjectNode decision = object(
            "universe_key", universe,
            "publication_id", batchId,
            "instrument_key", canonicalKey,
            "calculation_version", LEGACY_CALCULATION_VERSION,
            "configuration_hash", LEGACY_CONFIGURATION_HASH,
            "input_hash", firstText(payloadNode, "input_hash"),
            "ticker", ticker,
            "exchange", exchange,
            "score", numeric(payloadNode, "score", "jev_score"),
            "verdict", firstText(payloadNode, "verdict", "decision"),
            "horizon", text(row, "horizon_tag"),
            "stage2_passed", integerNullable(payloadNode, "stage2_passed"),
            "last_price_decimal", text(row, "ltp"),
            "row_payload_json", payload,
            "legacy_source_row_json", row.toString(),
            "content_hash", sourceHash,
            "source_updated_at", updatedAt,
            "synced_at", now()
        );
        records.add(target(
            "investiq_equity_decisions",
            List.of(
                "universe_key", "publication_id", "instrument_key",
                "calculation_version", "configuration_hash"
            ),
            decision,
            false,
            true
        ));

        if (isActive) {
            ObjectNode indicators = object(
                "adx_14", rawValue(row, "adx_14"),
                "choppiness_14", rawValue(row, "choppiness_14"),
                "piotroski_f", rawValue(row, "piotroski_f"),
                "altman_z", rawValue(row, "altman_z"),
                "promoter_pledge_pct", rawValue(row, "promoter_pledge_pct")
            );
            ObjectNode inputHashes = payloadNode.path("input_hashes").isObject()
                ? ((ObjectNode) payloadNode.path("input_hashes")).deepCopy()
                : object();
            ObjectNode summary = object(
                "universe_key", universe,
                "publication_id", batchId,
                "instrument_key", canonicalKey,
                "calculation_version", LEGACY_CALCULATION_VERSION,
                "configuration_hash", LEGACY_CONFIGURATION_HASH,
                "mic", text(instrument.values(), "mic"),
                "ticker", ticker,
                "exchange", exchange,
                "sector", text(row, "sector"),
                "indicators_json", indicators.toString(),
                "input_hashes_json", inputHashes.toString(),
                "calculated_at", updatedAt,
                "score", numeric(payloadNode, "score", "jev_score"),
                "verdict", firstText(payloadNode, "verdict", "decision"),
                "horizon", text(row, "horizon_tag"),
                "stage2_passed", integerNullable(payloadNode, "stage2_passed"),
                "last_price_decimal", text(row, "ltp"),
                "change_pct_decimal", text(row, "change_pct"),
                "volume_decimal", text(row, "volume"),
                "spread_pct_decimal", text(row, "spread_pct"),
                "turnover_20d_decimal", text(row, "turnover_20d"),
                "adx_14", numeric(row, "adx_14"),
                "choppiness_14", numeric(row, "choppiness_14"),
                "piotroski_f", numeric(row, "piotroski_f"),
                "altman_z", numeric(row, "altman_z"),
                "promoter_pledge_pct_decimal", text(row, "promoter_pledge_pct"),
                "positive_checks", integerNullable(row, "positive_checks"),
                "return_1d_pct_decimal", text(row, "return_1d_pct"),
                "return_1m_pct_decimal", text(row, "return_1m_pct"),
                "return_3m_pct_decimal", text(row, "return_3m_pct"),
                "is_fno", integerOr(row, "is_fno", 0),
                "is_locked", integerOr(row, "is_locked", 0),
                "content_hash", sourceHash,
                "source_updated_at", updatedAt,
                "synced_at", now()
            );
            records.add(target(
                "investiq_equity_summary",
                List.of("universe_key", "publication_id", "instrument_key"),
                summary,
                false,
                true
            ));
        }
        return records;
    }

    private List<TargetRecord> mapPipelineJob(JsonNode row, String sourceHash) {
        String jobKey = requiredText(row, "job_key", "MISSING_SOURCE_KEY");
        String status = normalizeJobStatus(
            requiredText(row, "status", "MISSING_JOB_STATUS")
        );
        String metadata = row.toString();
        ObjectNode execution = object(
            "execution_id", "legacy-current-" + sha256(jobKey),
            "job_key", jobKey,
            "source", LEGACY_SOURCE,
            "idempotency_key", LEGACY_JOB_IDEMPOTENCY_KEY,
            "status", status,
            "started_at", requiredText(row, "started_at", "MISSING_JOB_TIMESTAMP"),
            "finished_at", text(row, "finished_at"),
            "rows_read", null,
            "rows_written", null,
            "checkpoint_before", null,
            "checkpoint_after", null,
            "error_code", null,
            "error_message", text(row, "error"),
            "metadata_json", metadata,
            "content_hash", sourceHash
        );
        return List.of(target(
            "investiq_job_executions",
            List.of("execution_id"),
            execution,
            false,
            true
        ));
    }

    private TargetRecord instrumentRecord(
        String legacyKey,
        String ticker,
        String exchangeValue,
        String name,
        String tradingSymbol,
        String isin,
        String segment,
        String instrumentType,
        String sourcePayload,
        String sourceUpdatedAt,
        String contentHash,
        boolean updateExisting
    ) {
        if (legacyKey == null || legacyKey.isBlank()) {
            throw failure(null, "UNMAPPABLE_INSTRUMENT");
        }
        String exchange = normalizeExchange(exchangeValue, segment, legacyKey);
        String mic = micForExchange(exchange);
        String displayTicker = ticker == null || ticker.isBlank()
            ? tickerFromProviderKey(legacyKey)
            : ticker.trim().toUpperCase(Locale.ROOT);
        if (displayTicker.isBlank()) {
            throw failure(null, "UNMAPPABLE_INSTRUMENT");
        }
        String canonical = mic + "|LEGACY_GGHP:"
            + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(legacyKey.getBytes(StandardCharsets.UTF_8));
        String payload = sourcePayload == null || sourcePayload.isBlank()
            ? "{}"
            : sourcePayload;
        JsonNode parsedPayload = parseJson(payload, "legacy-instrument", "INVALID_INSTRUMENT_JSON");
        if (!parsedPayload.isObject()) {
            payload = object("legacy_payload", payload).toString();
        }
        ObjectNode providerIds = object(
            "legacy_gghp", legacyKey,
            "upstox", legacyKey
        );
        ObjectNode value = object(
            "instrument_key", canonical,
            "mic", mic,
            "exchange", exchange,
            "identity_scheme", "LEGACY_PROVIDER_KEY",
            "ticker", displayTicker,
            "trading_symbol", tradingSymbol,
            "isin", isin,
            "display_name", name,
            "segment", segment,
            "instrument_type", instrumentType,
            "is_active", 1,
            "identity_source", LEGACY_SOURCE,
            "provider_ids_json", providerIds.toString(),
            "source_version", null,
            "source_payload_json", payload,
            "content_hash", contentHash,
            "source_updated_at", sourceUpdatedAt,
            "synced_at", now()
        );
        return target(
            "investiq_instruments",
            List.of("instrument_key"),
            value,
            !updateExisting,
            updateExisting
        );
    }

    private Set<String> discoverSourceTables() {
        JsonNode rows = sqlClient.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name",
            List.of()
        );
        Set<String> result = new LinkedHashSet<>();
        for (JsonNode row : rows) {
            String name = text(row, "name");
            if (name == null || name.startsWith("sqlite_") || name.startsWith("investiq_")) {
                continue;
            }
            result.add(name);
        }
        return result;
    }

    private TableSchema inspectSourceSchema(LegacyGghpTable table) {
        JsonNode columns = sqlClient.execute(
            "PRAGMA table_info(" + identifier(table.tableName()) + ")",
            List.of()
        );
        Set<String> actualColumns = new LinkedHashSet<>();
        List<String> primaryKey = new ArrayList<>();
        List<String> signature = new ArrayList<>();
        Map<String, String> columnTypes = new HashMap<>();
        for (JsonNode column : columns) {
            String name = requiredText(
                column, "name", "INVALID_SOURCE_SCHEMA"
            );
            actualColumns.add(name);
            String type = textOr(column, "type", "");
            columnTypes.put(name, type);
            signature.add(name + ":" + type + ":" + textOr(column, "notnull", "0"));
            if (longOr(column, "pk", 0) > 0) {
                primaryKey.add((int) longOr(column, "pk", 0) + ":" + name);
            }
        }
        if (actualColumns.isEmpty()) {
            throw failure(table.tableName(), "SOURCE_TABLE_MISSING");
        }
        List<String> orderedPrimaryKey = primaryKey.stream()
            .sorted(Comparator.comparingInt(value ->
                Integer.parseInt(value.substring(0, value.indexOf(':')))))
            .map(value -> value.substring(value.indexOf(':') + 1))
            .toList();
        if (!orderedPrimaryKey.equals(table.primaryKey())) {
            throw failure(table.tableName(), "SOURCE_PRIMARY_KEY_MISMATCH");
        }
        Set<String> unknown = new HashSet<>(actualColumns);
        unknown.removeAll(table.allowedColumns());
        if (!unknown.isEmpty()) {
            throw failure(table.tableName(), "UNMAPPED_SOURCE_COLUMN");
        }
        Set<String> missing = new HashSet<>(table.allowedColumns());
        missing.removeAll(table.optionalColumns());
        missing.removeAll(actualColumns);
        if (!missing.isEmpty()) {
            throw failure(table.tableName(), "REQUIRED_SOURCE_COLUMN_MISSING");
        }
        signature.sort(String::compareTo);
        return new TableSchema(
            actualColumns,
            Map.copyOf(columnTypes),
            sha256(table.tableName() + "|" + signature)
        );
    }

    private void inspectDestinationSchema() {
        Set<String> tables = new HashSet<>();
        Map<String, String> actualDefinitions = new HashMap<>();
        JsonNode actualObjects = sqlClient.execute(
            "SELECT type, name, sql FROM sqlite_master "
                + "WHERE type IN ('table', 'index')",
            List.of()
        );
        for (JsonNode row : actualObjects) {
            String type = text(row, "type");
            String name = text(row, "name");
            String definition = text(row, "sql");
            if ("table".equals(type) && name != null) {
                tables.add(name);
            }
            if (type != null && name != null && definition != null) {
                actualDefinitions.put(
                    schemaObjectKey(type, name),
                    comparableSchemaDefinition(definition)
                );
            }
        }
        if (!tables.containsAll(DESTINATION_TABLES)) {
            throw failure("investiq_schema_migrations", "DESTINATION_SCHEMA_INCOMPLETE");
        }
        List<SchemaObject> expectedObjects = expectedSchemaObjects();
        for (SchemaObject expected : expectedObjects) {
            String actual = actualDefinitions.get(
                schemaObjectKey(expected.type(), expected.name())
            );
            if (actual == null
                || !actual.equals(comparableSchemaDefinition(expected.definition()))) {
                throw failure(expected.name(), "DESTINATION_SCHEMA_INCOMPATIBLE");
            }
        }
        String schemaChecksum = schemaChecksum(expectedObjects);
        if (!V001_SCHEMA_CHECKSUM.equals(schemaChecksum)) {
            throw failure(
                "investiq_schema_migrations",
                "DESTINATION_SCHEMA_DEFINITION_INVALID"
            );
        }
        JsonNode migration = sqlClient.execute(
            "SELECT version, checksum FROM investiq_schema_migrations WHERE version = ?",
            List.of("V001")
        );
        if (migration == null || !migration.isArray() || migration.size() != 1
            || !"V001".equals(text(migration.get(0), "version"))) {
            throw failure(
                "investiq_schema_migrations",
                "DESTINATION_SCHEMA_VERSION_MISMATCH"
            );
        }
        if (!schemaChecksum.equals(text(migration.get(0), "checksum"))) {
            throw failure(
                "investiq_schema_migrations",
                "DESTINATION_SCHEMA_CHECKSUM_MISMATCH"
            );
        }
        List<String> historyPrimaryKey = primaryKeyColumns("investiq_equity_history");
        if (!historyPrimaryKey.equals(List.of("instrument_key", "source"))) {
            throw failure(
                "investiq_equity_history",
                "HISTORY_SCHEMA_REQUIRES_ONE_ROW_PER_SOURCE"
            );
        }
        List<String> thesisPrimaryKey = primaryKeyColumns("investiq_ai_theses");
        if (!thesisPrimaryKey.equals(List.of("source", "thesis_key"))) {
            throw failure("investiq_ai_theses", "THESIS_SCHEMA_INCOMPATIBLE");
        }
    }

    private List<SchemaObject> expectedSchemaObjects() {
        String schema;
        try (InputStream input = new ClassPathResource(V001_SCHEMA_RESOURCE).getInputStream()) {
            schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw failure(
                "investiq_schema_migrations",
                "DESTINATION_SCHEMA_DEFINITION_UNAVAILABLE"
            );
        }
        String withoutComments = Pattern.compile("(?m)^\\s*--.*(?:\\r?\\n|$)")
            .matcher(schema)
            .replaceAll("");
        List<SchemaObject> objects = new ArrayList<>();
        for (String statement : withoutComments.split(";")) {
            String candidate = statement.trim();
            Matcher matcher = CREATE_SCHEMA_OBJECT.matcher(candidate);
            if (matcher.matches()) {
                String type = matcher.group(1).toLowerCase(Locale.ROOT);
                String name = matcher.group(2);
                objects.add(new SchemaObject(
                    type,
                    name,
                    candidate,
                    canonicalSchemaDefinition(candidate)
                ));
            }
        }
        Set<String> tables = new HashSet<>();
        Set<String> indexes = new HashSet<>();
        for (SchemaObject object : objects) {
            ("table".equals(object.type()) ? tables : indexes).add(object.name());
        }
        if (!tables.equals(DESTINATION_TABLES) || !indexes.equals(DESTINATION_INDEXES)) {
            throw failure(
                "investiq_schema_migrations",
                "DESTINATION_SCHEMA_DEFINITION_INVALID"
            );
        }
        return List.copyOf(objects);
    }

    private String schemaChecksum(List<SchemaObject> objects) {
        return sha256(objects.stream()
            .map(SchemaObject::canonicalDefinition)
            .reduce((first, second) -> first + "\n" + second)
            .orElse(""));
    }

    private String comparableSchemaDefinition(String definition) {
        return canonicalSchemaDefinition(definition)
            .replaceFirst(
                "^create (table|index) if not exists ",
                "create $1 "
            );
    }

    private String canonicalSchemaDefinition(String definition) {
        return definition.trim()
            .replaceAll("\\s+", " ")
            .toLowerCase(Locale.ROOT);
    }

    private String schemaObjectKey(String type, String name) {
        return type.toLowerCase(Locale.ROOT) + ":" + name;
    }

    private List<String> primaryKeyColumns(String tableName) {
        JsonNode columns = sqlClient.execute(
            "PRAGMA table_info(" + identifier(tableName) + ")",
            List.of()
        );
        return primaryKeyColumns(columns);
    }

    private List<String> primaryKeyColumns(JsonNode columns) {
        List<String> keys = new ArrayList<>();
        for (JsonNode column : columns) {
            long ordinal = longOr(column, "pk", 0);
            if (ordinal > 0) {
                keys.add(ordinal + ":" + text(column, "name"));
            }
        }
        return keys.stream()
            .sorted(Comparator.comparingLong(value ->
                Long.parseLong(value.substring(0, value.indexOf(':')))))
            .map(value -> value.substring(value.indexOf(':') + 1))
            .toList();
    }

    private Map<String, ActivePublication> loadActivePublications(
        boolean tablePresent,
        TableSchema schema
    ) {
        Map<String, ActivePublication> result = new HashMap<>();
        if (!tablePresent || schema == null) {
            return result;
        }
        JsonNode rows = sqlClient.execute(
            "SELECT universe_key, active_batch_id, published_at_ist, "
                + "total_symbols, stats_json FROM equity_scanner_meta "
                + "ORDER BY universe_key",
            List.of()
        );
        for (JsonNode row : rows) {
            String universe = requiredText(row, "universe_key", "MISSING_SOURCE_KEY");
            result.put(
                universe,
                new ActivePublication(
                    requiredText(row, "active_batch_id", "MISSING_ACTIVE_BATCH"),
                    requiredText(row, "published_at_ist", "MISSING_PUBLICATION_TIME"),
                    longOr(row, "total_symbols", 0),
                    requiredText(row, "stats_json", "MISSING_PUBLICATION_STATS"),
                    sourceRowHash(LegacyGghpTable.SCANNER_META, schema, row)
                )
            );
        }
        return result;
    }

    private void initializeLegacyPublicationPointers(
        Map<String, ActivePublication> activePublications,
        Map<LegacyGghpTable, TableSchema> schemas
    ) {
        if (activePublications.isEmpty()) {
            return;
        }
        TableSchema featureSchema = schemas.get(LegacyGghpTable.SCANNER_FEATURES);
        if (featureSchema == null) {
            throw failure("equity_scanner_features", "ACTIVE_FEATURE_TABLE_MISSING");
        }
        if (!localProfile && (!"turso".equalsIgnoreCase(executionStore)
            || !leaseRepository.supportsCrossProcessLeases())) {
            throw failure(null, "DURABLE_PUBLICATION_LEASE_REQUIRED");
        }
        activePublications.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                String universe = entry.getKey();
                String leaseKey = "equity-publication:" + universe;
                String owner = UUID.randomUUID().toString();
                DurableJobLease lease = DurableJobLease.tryAcquire(
                    leaseRepository,
                    clock,
                    leaseKey,
                    owner,
                    Duration.ofHours(1),
                    Duration.ofMinutes(5),
                    Thread.currentThread()
                ).orElseThrow(() -> failure(null, "PUBLICATION_LEASE_BUSY"));
                try (lease) {
                    lease.assertOwned();
                    verifyLegacyActivePublication(universe, entry.getValue(), featureSchema);
                    initializeLegacyPointerIfAbsent(universe, entry.getValue(), leaseKey, owner);
                }
            });
    }

    private void verifyLegacyActivePublication(
        String universe,
        ActivePublication active,
        TableSchema featureSchema
    ) {
        JsonNode metadata = sqlClient.execute(
            "SELECT source, status, total_symbols, stats_json, content_hash "
                + "FROM investiq_equity_publications "
                + "WHERE universe_key = ? AND publication_id = ? LIMIT 1",
            List.of(universe, active.publicationId())
        );
        if (metadata == null || !metadata.isArray() || metadata.size() != 1) {
            throw failure("equity_scanner_meta", "ACTIVE_PUBLICATION_METADATA_MISSING");
        }
        JsonNode metadataRow = metadata.get(0);
        if (!LEGACY_SCANNER_SOURCE.equals(text(metadataRow, "source"))
            || !Set.of("STAGING", "READY").contains(text(metadataRow, "status"))
            || longOr(metadataRow, "total_symbols", -1) != active.totalSymbols()
            || !active.statsJson().equals(text(metadataRow, "stats_json"))
            || !active.contentHash().equals(text(metadataRow, "content_hash"))) {
            throw failure("equity_scanner_meta", "ACTIVE_PUBLICATION_METADATA_MISMATCH");
        }

        String cursor = "";
        long verifiedRows = 0;
        while (true) {
            JsonNode sourceRows = readActiveFeatureBatch(
                universe, active.publicationId(), cursor, featureSchema
            );
            if (sourceRows == null || !sourceRows.isArray()) {
                throw failure("equity_scanner_features", "INVALID_ACTIVE_FEATURE_RESULT");
            }
            if (sourceRows.isEmpty()) {
                break;
            }
            Map<String, String> expectedHashes = new LinkedHashMap<>();
            String previousCursor = cursor;
            Map<String, Long> counts = new HashMap<>();
            Map<String, ActivePublication> oneActive = Map.of(universe, active);
            for (JsonNode row : sourceRows) {
                String key = requiredText(
                    row, "instrument_key", "MISSING_SCANNER_INSTRUMENT"
                );
                if (key.compareTo(previousCursor) <= 0
                    || !universe.equals(text(row, "universe_key"))
                    || !active.publicationId().equals(text(row, "batch_id"))) {
                    throw failure(
                        "equity_scanner_features",
                        "ACTIVE_FEATURE_ORDER_OR_IDENTITY_MISMATCH"
                    );
                }
                previousCursor = key;
                String rowHash = sourceRowHash(
                    LegacyGghpTable.SCANNER_FEATURES,
                    featureSchema,
                    row
                );
                List<TargetRecord> mapped = mapScannerFeature(
                    row,
                    rowHash,
                    counts,
                    oneActive
                );
                TargetRecord decision = mapped.stream()
                    .filter(record -> record.destinationTable()
                        .equals("investiq_equity_decisions"))
                    .findFirst()
                    .orElseThrow(() -> failure(
                        "equity_scanner_features", "ACTIVE_DECISION_MAPPING_MISSING"
                    ));
                String canonicalKey = text(decision.values(), "instrument_key");
                if (expectedHashes.put(canonicalKey, rowHash) != null) {
                    throw failure("equity_scanner_features", "DUPLICATE_ACTIVE_INSTRUMENT");
                }
            }
            verifyActiveFeatureHashes(universe, active.publicationId(), expectedHashes);
            verifiedRows += sourceRows.size();
            cursor = previousCursor;
        }
        if (verifiedRows != active.totalSymbols()) {
            throw failure("equity_scanner_features", "ACTIVE_PUBLICATION_COUNT_MISMATCH");
        }
        JsonNode counts = sqlClient.execute(
            "SELECT "
                + "(SELECT COUNT(*) FROM investiq_equity_decisions "
                + "WHERE universe_key = ? AND publication_id = ?) AS decisions_count, "
                + "(SELECT COUNT(*) FROM investiq_equity_summary "
                + "WHERE universe_key = ? AND publication_id = ?) AS summaries_count, "
                + "(SELECT COUNT(*) FROM investiq_equity_decisions "
                + "WHERE universe_key = ? AND publication_id = ? "
                + "AND content_hash IS NULL) AS missing_decision_hashes, "
                + "(SELECT COUNT(*) FROM investiq_equity_summary "
                + "WHERE universe_key = ? AND publication_id = ? "
                + "AND content_hash IS NULL) AS missing_summary_hashes",
            List.of(
                universe, active.publicationId(),
                universe, active.publicationId(),
                universe, active.publicationId(),
                universe, active.publicationId()
            )
        );
        if (counts == null || !counts.isArray() || counts.size() != 1
            || longOr(counts.get(0), "decisions_count", -1) != active.totalSymbols()
            || longOr(counts.get(0), "summaries_count", -1) != active.totalSymbols()
            || longOr(counts.get(0), "missing_decision_hashes", -1) != 0
            || longOr(counts.get(0), "missing_summary_hashes", -1) != 0) {
            throw failure("equity_scanner_features", "ACTIVE_PUBLICATION_DESTINATION_MISMATCH");
        }
    }

    private JsonNode readActiveFeatureBatch(
        String universe,
        String publicationId,
        String cursor,
        TableSchema schema
    ) {
        List<String> selected = new ArrayList<>();
        for (String column : LegacyGghpTable.SCANNER_FEATURES.allowedColumns().stream()
            .sorted().toList()) {
            if (!schema.columns().contains(column)) {
                selected.add("NULL AS " + identifier(column));
                continue;
            }
            String quoted = identifier(column);
            String type = schema.columnTypes().getOrDefault(column, "")
                .toUpperCase(Locale.ROOT);
            selected.add(type.contains("TEXT") || type.contains("CHAR")
                || type.contains("CLOB") || type.contains("BLOB")
                ? quoted
                : "CAST(" + quoted + " AS TEXT) AS " + quoted);
        }
        return sqlClient.execute(
            "SELECT " + String.join(", ", selected)
                + " FROM equity_scanner_features "
                + "WHERE universe_key = ? AND batch_id = ? AND instrument_key > ? "
                + "ORDER BY instrument_key LIMIT ?",
            List.of(universe, publicationId, cursor, properties.getBatchSize())
        );
    }

    private void verifyActiveFeatureHashes(
        String universe,
        String publicationId,
        Map<String, String> expectedHashes
    ) {
        if (expectedHashes.isEmpty()) {
            return;
        }
        String placeholders = String.join(
            ", ",
            java.util.Collections.nCopies(expectedHashes.size(), "?")
        );
        List<Object> arguments = new ArrayList<>();
        arguments.add(universe);
        arguments.add(publicationId);
        arguments.addAll(expectedHashes.keySet());
        JsonNode rows = sqlClient.execute(
            "SELECT d.instrument_key, d.content_hash AS decision_hash, "
                + "s.content_hash AS summary_hash "
                + "FROM investiq_equity_decisions d "
                + "LEFT JOIN investiq_equity_summary s "
                + "ON s.universe_key = d.universe_key "
                + "AND s.publication_id = d.publication_id "
                + "AND s.instrument_key = d.instrument_key "
                + "WHERE d.universe_key = ? AND d.publication_id = ? "
                + "AND d.instrument_key IN (" + placeholders + ")",
            arguments
        );
        if (rows == null || !rows.isArray() || rows.size() != expectedHashes.size()) {
            throw failure("equity_scanner_features", "ACTIVE_PUBLICATION_HASH_MISMATCH");
        }
        for (JsonNode row : rows) {
            String key = text(row, "instrument_key");
            String expected = expectedHashes.get(key);
            if (expected == null
                || !expected.equals(text(row, "decision_hash"))
                || !expected.equals(text(row, "summary_hash"))) {
                throw failure("equity_scanner_features", "ACTIVE_PUBLICATION_HASH_MISMATCH");
            }
        }
    }

    private void initializeLegacyPointerIfAbsent(
        String universe,
        ActivePublication active,
        String leaseKey,
        String leaseOwner
    ) {
        JsonNode existing = loadPublicationPointer(universe);
        if (existing != null) {
            if (!validPublicationPointer(existing)) {
                throw failure(
                    "equity_scanner_meta",
                    "ACTIVE_PUBLICATION_POINTER_INVALID"
                );
            }
            if (!matchesExpectedLegacyPublication(existing, active)) {
                throw failure(
                    "equity_scanner_meta",
                    "DESTINATION_PUBLICATION_POINTER_MISMATCH"
                );
            }
            return;
        }
        String now = now();
        JsonNode ready = sqlClient.execute(
            "UPDATE investiq_equity_publications SET status = 'READY', "
                + "is_active = 1, synced_at = ? "
                + "WHERE universe_key = ? AND publication_id = ? "
                + "AND source = ? AND status IN ('STAGING', 'READY') "
                + "AND total_symbols = ? AND content_hash = ? "
                + "RETURNING publication_id",
            List.of(
                now,
                universe,
                active.publicationId(),
                LEGACY_SCANNER_SOURCE,
                active.totalSymbols(),
                active.contentHash()
            )
        );
        if (ready == null || !ready.isArray() || ready.size() != 1) {
            throw failure("equity_scanner_meta", "ACTIVE_PUBLICATION_NOT_READY");
        }
        String leaseClause = leaseRepository.supportsCrossProcessLeases()
            ? "AND EXISTS (SELECT 1 FROM investiq_job_leases "
                + "WHERE lease_key = ? AND owner = ? AND expires_at > ?) "
            : "";
        List<Object> args = new ArrayList<>(List.of(
            universe,
            active.publicationId(),
            now,
            universe,
            active.publicationId(),
            LEGACY_SCANNER_SOURCE,
            active.totalSymbols(),
            active.contentHash()
        ));
        if (leaseRepository.supportsCrossProcessLeases()) {
            args.add(leaseKey);
            args.add(leaseOwner);
            args.add(LEASE_TIMESTAMP.format(clock.instant()));
        }
        args.add(universe);
        sqlClient.execute(
            "INSERT INTO investiq_equity_publication_pointer "
                + "(universe_key, publication_id, updated_at) "
                + "SELECT ?, ?, ? WHERE EXISTS (SELECT 1 "
                + "FROM investiq_equity_publications WHERE universe_key = ? "
                + "AND publication_id = ? AND source = ? AND status = 'READY' "
                + "AND total_symbols = ? AND content_hash = ?) "
                + leaseClause
                + "AND NOT EXISTS (SELECT 1 FROM investiq_equity_publication_pointer "
                + "WHERE universe_key = ?) ON CONFLICT(universe_key) DO NOTHING "
                + "RETURNING publication_id",
            args
        );
        JsonNode pointer = loadPublicationPointer(universe);
        if (pointer == null || !validPublicationPointer(pointer)) {
            throw failure(
                "equity_scanner_meta",
                "ACTIVE_PUBLICATION_POINTER_INITIALIZATION_FAILED"
            );
        }
        if (!matchesExpectedLegacyPublication(pointer, active)) {
            throw failure(
                "equity_scanner_meta",
                "DESTINATION_PUBLICATION_POINTER_MISMATCH"
            );
        }
    }

    private void verifyExistingLegacyPublicationPointers(
        Map<String, ActivePublication> activePublications
    ) {
        for (Map.Entry<String, ActivePublication> entry : activePublications.entrySet()) {
            JsonNode pointer = loadPublicationPointer(entry.getKey());
            if (pointer == null) {
                continue;
            }
            if (!validPublicationPointer(pointer)) {
                throw failure(
                    "equity_scanner_meta",
                    "ACTIVE_PUBLICATION_POINTER_INVALID"
                );
            }
            if (!matchesExpectedLegacyPublication(pointer, entry.getValue())) {
                throw failure(
                    "equity_scanner_meta",
                    "DESTINATION_PUBLICATION_POINTER_MISMATCH"
                );
            }
        }
    }

    private boolean matchesExpectedLegacyPublication(
        JsonNode pointer,
        ActivePublication expected
    ) {
        return LEGACY_SCANNER_SOURCE.equals(text(pointer, "source"))
            && expected.publicationId().equals(text(pointer, "publication_id"))
            && expected.totalSymbols() == longOr(pointer, "total_symbols", -1)
            && expected.contentHash().equals(text(pointer, "content_hash"));
    }

    private JsonNode loadPublicationPointer(String universe) {
        JsonNode rows = sqlClient.execute(
            "SELECT p.publication_id, p.source, p.status, p.total_symbols, p.content_hash, "
                + "(SELECT COUNT(*) FROM investiq_equity_decisions d "
                + "WHERE d.universe_key = p.universe_key "
                + "AND d.publication_id = p.publication_id) AS decisions_count, "
                + "(SELECT COUNT(*) FROM investiq_equity_summary s "
                + "WHERE s.universe_key = p.universe_key "
                + "AND s.publication_id = p.publication_id) AS summaries_count, "
                + "(SELECT COUNT(*) FROM investiq_equity_decisions d "
                + "WHERE d.universe_key = p.universe_key "
                + "AND d.publication_id = p.publication_id AND d.content_hash IS NULL) "
                + "AS missing_decision_hashes, "
                + "(SELECT COUNT(*) FROM investiq_equity_summary s "
                + "WHERE s.universe_key = p.universe_key "
                + "AND s.publication_id = p.publication_id AND s.content_hash IS NULL) "
                + "AS missing_summary_hashes "
                + "FROM investiq_equity_publication_pointer a "
                + "JOIN investiq_equity_publications p "
                + "ON p.universe_key = a.universe_key "
                + "AND p.publication_id = a.publication_id "
                + "WHERE a.universe_key = ? LIMIT 1",
            List.of(universe)
        );
        return rows != null && rows.isArray() && rows.size() == 1 ? rows.get(0) : null;
    }

    private boolean validPublicationPointer(JsonNode pointer) {
        long total = longOr(pointer, "total_symbols", -1);
        return "READY".equals(text(pointer, "status"))
            && text(pointer, "publication_id") != null
            && text(pointer, "content_hash") != null
            && !text(pointer, "content_hash").isBlank()
            && total >= 0
            && longOr(pointer, "decisions_count", -1) == total
            && longOr(pointer, "summaries_count", -1) == total
            && longOr(pointer, "missing_decision_hashes", -1) == 0
            && longOr(pointer, "missing_summary_hashes", -1) == 0;
    }

    private Checkpoint readCheckpoint(
        String dataset,
        String schemaFingerprint,
        String phase
    ) {
        JsonNode rows = sqlClient.execute(
            "SELECT status, checkpoint_json, source_version "
                + "FROM investiq_source_sync_state "
                + "WHERE source = ? AND dataset = ?",
            List.of(MIGRATION_SOURCE, dataset)
        );
        if (rows.isEmpty()) {
            return Checkpoint.empty(schemaFingerprint);
        }
        JsonNode row = rows.get(0);
        if (!properties.getMigrationId().equals(text(row, "source_version"))) {
            throw failure(null, "MIGRATION_ID_MISMATCH");
        }
        String raw = text(row, "checkpoint_json");
        JsonNode value = raw == null ? object() : parseJson(
            raw, "investiq_source_sync_state", "INVALID_CHECKPOINT"
        );
        if (!schemaFingerprint.equals(text(value, "schema_fingerprint"))) {
            throw failure(null, "SOURCE_SCHEMA_CHANGED");
        }
        boolean complete = "SUCCEEDED".equals(text(row, "status"))
            && value.path("complete").asBoolean(false);
        if ("catchup".equals(phase) && complete) {
            return Checkpoint.empty(schemaFingerprint);
        }
        ObjectNode lastKey = value.path("last_key").isObject()
            ? ((ObjectNode) value.path("last_key")).deepCopy()
            : null;
        Map<String, Long> counts = new HashMap<>();
        JsonNode countsNode = value.path("publication_counts");
        if (countsNode.isObject()) {
            countsNode.fields().forEachRemaining(entry ->
                counts.put(entry.getKey(), entry.getValue().asLong())
            );
        }
        return new Checkpoint(
            lastKey,
            textOr(value, "fingerprint", INITIAL_FINGERPRINT),
            longOr(value, "processed_rows", 0),
            counts,
            complete
        );
    }

    private ObjectNode checkpoint(
        String schemaFingerprint,
        ObjectNode lastKey,
        String fingerprint,
        long processedRows,
        Map<String, Long> publicationCounts,
        boolean complete
    ) {
        ObjectNode counts = object();
        publicationCounts.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> counts.put(entry.getKey(), entry.getValue()));
        ObjectNode value = object(
            "schema_fingerprint", schemaFingerprint,
            "last_key", lastKey,
            "fingerprint", fingerprint,
            "processed_rows", processedRows,
            "publication_counts", counts,
            "complete", complete
        );
        return value;
    }

    private void saveCheckpoint(
        String dataset,
        String status,
        ObjectNode checkpoint,
        String schemaFingerprint,
        String errorCode
    ) {
        String attemptedAt = now();
        sqlClient.execute(
            "INSERT INTO investiq_source_sync_state ("
                + "source, dataset, status, checkpoint_json, source_version, "
                + "last_attempted_at, last_succeeded_at, last_error_code, "
                + "last_error_message, retry_count, content_hash, updated_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, ?, ?) "
                + "ON CONFLICT(source, dataset) DO UPDATE SET "
                + "status = excluded.status, checkpoint_json = excluded.checkpoint_json, "
                + "source_version = excluded.source_version, "
                + "last_attempted_at = excluded.last_attempted_at, "
                + "last_succeeded_at = CASE WHEN excluded.status = 'SUCCEEDED' "
                + "THEN excluded.last_attempted_at "
                + "ELSE investiq_source_sync_state.last_succeeded_at END, "
                + "last_error_code = excluded.last_error_code, "
                + "last_error_message = NULL, "
                + "retry_count = CASE WHEN excluded.status = 'FAILED' "
                + "THEN investiq_source_sync_state.retry_count + 1 "
                + "ELSE investiq_source_sync_state.retry_count END, "
                + "content_hash = excluded.content_hash, updated_at = excluded.updated_at",
            args(
                MIGRATION_SOURCE,
                dataset,
                status,
                checkpoint.toString(),
                properties.getMigrationId(),
                attemptedAt,
                "SUCCEEDED".equals(status) ? attemptedAt : null,
                errorCode,
                schemaFingerprint,
                attemptedAt
            )
        );
    }

    private void saveExecution(
        String executionId,
        String status,
        String errorCode,
        long rowsRead
    ) {
        String startedAt = now();
        ObjectNode metadata = object(
            "migration_id", properties.getMigrationId(),
            "mode", properties.getMode().name(),
            "batch_size", properties.getBatchSize()
        );
        sqlClient.execute(
            "INSERT INTO investiq_job_executions ("
                + "execution_id, job_key, source, idempotency_key, status, "
                + "started_at, finished_at, rows_read, rows_written, "
                + "checkpoint_before, checkpoint_after, error_code, error_message, "
                + "metadata_json, content_hash"
                + ") VALUES (?, 'legacy-data-migration', ?, ?, ?, ?, ?, ?, NULL, "
                + "NULL, NULL, ?, NULL, ?, ?) "
                + "ON CONFLICT(execution_id) DO UPDATE SET "
                + "status = excluded.status, finished_at = excluded.finished_at, "
                + "rows_read = excluded.rows_read, error_code = excluded.error_code, "
                + "metadata_json = excluded.metadata_json, "
                + "content_hash = excluded.content_hash "
                + "WHERE investiq_job_executions.content_hash IS NOT excluded.content_hash",
            args(
                executionId,
                LEGACY_SOURCE,
                executionId,
                status,
                startedAt,
                "RUNNING".equals(status) ? null : startedAt,
                rowsRead,
                errorCode,
                metadata.toString(),
                sha256(status + "|" + rowsRead + "|" + String.valueOf(errorCode))
            )
        );
    }

    private List<List<TargetRecord>> groupAndDedupe(List<TargetRecord> records) {
        Map<String, LinkedHashMap<String, TargetRecord>> grouped = new LinkedHashMap<>();
        for (TargetRecord record : records) {
            String groupKey = record.destinationTable() + "|"
                + record.insertOnly() + "|" + record.verifyContentHash();
            String key = record.primaryKey().stream()
                .map(column -> text(record.values(), column))
                .map(value -> value.length() + ":" + value)
                .reduce((first, second) -> first + second)
                .orElseThrow();
            TargetRecord previous = grouped
                .computeIfAbsent(groupKey, ignored -> new LinkedHashMap<>())
                .putIfAbsent(key, record);
            if (previous != null && !record.insertOnly()
                && !previous.contentHash().equals(record.contentHash())) {
                throw failure(null, "CONFLICTING_DUPLICATE_DESTINATION_KEY");
            }
        }
        List<String> groupNames = new ArrayList<>(grouped.keySet());
        groupNames.sort(Comparator
            .comparingInt((String name) -> destinationOrder(name.split("\\|", 2)[0]))
            .thenComparing(String::compareTo));
        List<List<TargetRecord>> result = new ArrayList<>();
        for (String name : groupNames) {
            result.add(new ArrayList<>(grouped.get(name).values()));
        }
        return result;
    }

    private int destinationOrder(String tableName) {
        int index = DESTINATION_WRITE_ORDER.indexOf(tableName);
        return index < 0 ? Integer.MAX_VALUE : index;
    }

    private void writeRecordBatches(List<TargetRecord> records) {
        for (TargetRecord record : records) {
            if (record.beforeSql() != null) {
                sqlClient.execute(record.beforeSql(), record.beforeArguments());
            }
        }
        int start = 0;
        while (start < records.size()) {
            int end = start;
            int bytes = 2;
            while (end < records.size()) {
                int recordBytes = records.get(end).values().toString()
                    .getBytes(StandardCharsets.UTF_8).length + 1;
                if (end > start && bytes + recordBytes > properties.getMaxBatchBytes()) {
                    break;
                }
                bytes += recordBytes;
                end++;
            }
            List<TargetRecord> batch = records.subList(start, end);
            sqlClient.execute(insertSql(batch), List.of(encodeRecords(batch)));
            start = end;
        }
    }

    private long verifyRecordBatches(List<TargetRecord> records, String sourceTable) {
        long verified = 0;
        int start = 0;
        while (start < records.size()) {
            int end = start;
            int bytes = 2;
            while (end < records.size()) {
                int recordBytes = records.get(end).verificationJson()
                    .getBytes(StandardCharsets.UTF_8).length + 1;
                if (end > start && bytes + recordBytes > properties.getMaxBatchBytes()) {
                    break;
                }
                bytes += recordBytes;
                end++;
            }
            List<TargetRecord> batch = records.subList(start, end);
            String sql = verificationSql(batch);
            JsonNode rows = sqlClient.execute(
                sql,
                List.of(encodeVerificationRecords(batch))
            );
            long count = rows.isArray() && !rows.isEmpty()
                ? longOr(rows.get(0), "verified_count", -1)
                : -1;
            if (count != batch.size()) {
                throw failure(sourceTable, "DESTINATION_CONTENT_MISMATCH");
            }
            verified += count;
            start = end;
        }
        return verified;
    }

    private String insertSql(List<TargetRecord> records) {
        TargetRecord first = records.get(0);
        List<String> columns = first.columns();
        String columnList = columns.stream().map(LegacyGghpMigrationService::identifier)
            .reduce((a, b) -> a + ", " + b).orElseThrow();
        String selectList = columns.stream()
            .map(column -> "json_extract(value, '$." + column + "')")
            .reduce((a, b) -> a + ", " + b).orElseThrow();
        String sql = "INSERT INTO " + identifier(first.destinationTable())
            + " (" + columnList + ") SELECT " + selectList
            + " FROM json_each(?) WHERE true";
        if (first.insertOnly()) {
            return sql + " ON CONFLICT ("
                + first.primaryKey().stream().map(LegacyGghpMigrationService::identifier)
                    .reduce((a, b) -> a + ", " + b).orElseThrow()
                + ") DO NOTHING";
        }
        String updates = columns.stream()
            .filter(column -> !first.primaryKey().contains(column))
            .map(column -> identifier(column) + " = excluded." + identifier(column))
            .reduce((a, b) -> a + ", " + b)
            .orElseThrow();
        String unchangedPredicate;
        if (columns.contains("content_hash")) {
            unchangedPredicate = "excluded.content_hash IS NOT "
                + identifier(first.destinationTable()) + ".content_hash";
        } else {
            unchangedPredicate = columns.stream()
                .filter(column -> !first.primaryKey().contains(column))
                .map(column -> "excluded." + identifier(column) + " IS NOT "
                    + identifier(first.destinationTable()) + "." + identifier(column))
                .reduce((a, b) -> a + " OR " + b)
                .orElse("0");
        }
        return sql + " ON CONFLICT ("
            + first.primaryKey().stream().map(LegacyGghpMigrationService::identifier)
                .reduce((a, b) -> a + ", " + b).orElseThrow()
            + ") DO UPDATE SET " + updates + " WHERE " + unchangedPredicate;
    }

    private String verificationSql(List<TargetRecord> records) {
        TargetRecord first = records.get(0);
        List<String> keys = first.primaryKey();
        List<String> keyColumns = keys.stream()
            .map(key -> "json_extract(value, '$." + key + "') AS " + identifier(key))
            .toList();
        boolean verifyHash = records.stream().anyMatch(TargetRecord::verifyContentHash);
        List<String> expectedColumns = new ArrayList<>(keyColumns);
        if (verifyHash) {
            expectedColumns.add(
                "json_extract(value, '$.content_hash') AS expected_hash"
            );
            expectedColumns.add(
                "json_extract(value, '$.expected_values') AS expected_values"
            );
        }
        String join = keys.stream()
            .map(key -> "d." + identifier(key) + " = e." + identifier(key))
            .reduce((a, b) -> a + " AND " + b)
            .orElseThrow();
        String match = "";
        if (verifyHash) {
            List<String> comparisons = new ArrayList<>();
            comparisons.add("d.content_hash IS e.expected_hash");
            first.columns().stream()
                .filter(column -> !keys.contains(column))
                .filter(column -> !MIGRATION_TIMESTAMP_COLUMNS.contains(column))
                .forEach(column -> comparisons.add(
                    "d." + identifier(column) + " IS "
                        + "json_extract(e.expected_values, '$." + column + "')"
                ));
            match = " AND " + String.join(" AND ", comparisons);
        }
        return "WITH expected AS (SELECT "
            + String.join(", ", expectedColumns)
            + " FROM json_each(?)) SELECT COUNT(*) AS verified_count "
            + "FROM expected e JOIN " + identifier(first.destinationTable())
            + " d ON " + join + " WHERE 1 = 1" + match;
    }

    private String encodeRecords(List<TargetRecord> records) {
        ArrayNode rows = objectMapper.createArrayNode();
        records.forEach(record -> rows.add(record.values()));
        return rows.toString();
    }

    private String encodeVerificationRecords(List<TargetRecord> records) {
        ArrayNode rows = objectMapper.createArrayNode();
        records.forEach(record -> {
            ObjectNode value = object();
            record.primaryKey().forEach(key ->
                copy(value, key, record.values().get(key))
            );
            if (record.verifyContentHash()) {
                value.put("content_hash", record.contentHash());
                ObjectNode expectedValues = value.putObject("expected_values");
                record.columns().stream()
                    .filter(column -> !record.primaryKey().contains(column))
                    .filter(column -> !MIGRATION_TIMESTAMP_COLUMNS.contains(column))
                    .forEach(column -> copy(
                        expectedValues,
                        column,
                        record.values().get(column)
                    ));
            }
            rows.add(value);
        });
        return rows.toString();
    }

    private void finalizeHistoricalPublicationCounts(
        Map<String, Long> counts,
        Map<String, ActivePublication> activePublications
    ) {
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            int separator = entry.getKey().indexOf('\u0000');
            if (separator < 1) {
                throw failure("equity_scanner_features", "INVALID_PUBLICATION_CHECKPOINT");
            }
            String universe = entry.getKey().substring(0, separator);
            String publicationId = entry.getKey().substring(separator + 1);
            long total = entry.getValue();
            ActivePublication active = activePublications.get(universe);
            if (active != null && active.publicationId().equals(publicationId)) {
                if (active.totalSymbols() != total) {
                    throw failure(
                        "equity_scanner_features",
                        "ACTIVE_PUBLICATION_COUNT_MISMATCH"
                    );
                }
                continue;
            }
            String hash = sha256(universe + "|" + publicationId + "|" + total);
            sqlClient.execute(
                "UPDATE investiq_equity_publications SET total_symbols = ?, "
                    + "content_hash = ?, synced_at = ? "
                    + "WHERE universe_key = ? AND publication_id = ? "
                    + "AND source = ? AND is_active = 0 "
                    + "AND (total_symbols IS NOT ? OR content_hash IS NOT ?)",
                args(
                    total,
                    hash,
                    now(),
                    universe,
                    publicationId,
                    LEGACY_SCANNER_SOURCE,
                    total,
                    hash
                )
            );
        }
    }

    private long detectTombstones(LegacyGghpTable table, boolean persist) {
        TombstoneQuery query = tombstoneQuery(table);
        if (query == null) {
            return 0;
        }
        long found = 0;
        int offset = 0;
        while (true) {
            List<Object> arguments = new ArrayList<>(query.arguments());
            arguments.add(properties.getBatchSize());
            arguments.add(offset);
            JsonNode rows = sqlClient.execute(query.sql(), arguments);
            if (!rows.isArray() || rows.isEmpty()) {
                return found;
            }
            found += rows.size();
            if (persist) {
                ArrayNode records = objectMapper.createArrayNode();
                for (JsonNode row : rows) {
                    String sourceKeyJson = requiredText(
                        row, "source_key_json", "INVALID_TOMBSTONE_CANDIDATE"
                    );
                    String destinationKeyJson = requiredText(
                        row, "destination_key_json", "INVALID_TOMBSTONE_CANDIDATE"
                    );
                    parseJson(sourceKeyJson, "tombstone", "INVALID_TOMBSTONE_CANDIDATE");
                    parseJson(destinationKeyJson, "tombstone", "INVALID_TOMBSTONE_CANDIDATE");
                    records.add(object(
                        "migration_id", properties.getMigrationId(),
                        "source_table", table.tableName(),
                        "source_key_json", sourceKeyJson,
                        "destination_table", text(row, "destination_table"),
                        "destination_key_json", destinationKeyJson,
                        "detected_at", now(),
                        "status", "DETECTED"
                    ));
                }
                sqlClient.execute(
                    "INSERT INTO investiq_migration_tombstones ("
                        + "migration_id, source_table, source_key_json, "
                        + "destination_table, destination_key_json, detected_at, status"
                        + ") SELECT json_extract(value, '$.migration_id'), "
                        + "json_extract(value, '$.source_table'), "
                        + "json_extract(value, '$.source_key_json'), "
                        + "json_extract(value, '$.destination_table'), "
                        + "json_extract(value, '$.destination_key_json'), "
                        + "json_extract(value, '$.detected_at'), "
                        + "json_extract(value, '$.status') FROM json_each(?) "
                        + "WHERE true ON CONFLICT DO NOTHING",
                    List.of(records.toString())
                );
            }
            offset += rows.size();
        }
    }

    private TombstoneQuery tombstoneQuery(LegacyGghpTable table) {
        String page = " LIMIT ? OFFSET ?";
        return switch (table) {
            case UNIVERSE -> new TombstoneQuery(
                "SELECT json_object('selection_key', d.universe_key) AS source_key_json, "
                    + "json_object('universe_key', d.universe_key, 'source', d.source) "
                    + "AS destination_key_json, 'investiq_universe_snapshots' "
                    + "AS destination_table FROM investiq_universe_snapshots d "
                    + "WHERE d.source = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM equity_universe s "
                    + "WHERE s.selection_key = d.universe_key) "
                    + "UNION ALL "
                    + "SELECT json_object('instrument_key', "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp')) "
                    + "AS source_key_json, json_object('instrument_key', i.instrument_key) "
                    + "AS destination_key_json, 'investiq_instruments' AS destination_table "
                    + "FROM investiq_instruments i WHERE i.identity_source = ? "
                    + "AND i.source_payload_json IS NOT NULL "
                    + "AND i.source_payload_json <> '{}' "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_universe s, json_each("
                    + "CASE WHEN json_type(s.universe_snapshot_json) = 'array' "
                    + "THEN s.universe_snapshot_json "
                    + "ELSE json_extract(s.universe_snapshot_json, '$.universe') END) l "
                    + "WHERE COALESCE(json_extract(l.value, '$.instrument_key'), "
                    + "json_extract(l.value, '$.key')) = "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp')) "
                    + "ORDER BY source_key_json" + page,
                List.of(LEGACY_SOURCE, LEGACY_SOURCE)
            );
            case ENRICHMENT -> new TombstoneQuery(
                "SELECT json_object('enrichment_key', d.cache_key) AS source_key_json, "
                    + "json_object('source', d.source, 'cache_key', d.cache_key) "
                    + "AS destination_key_json, 'investiq_equity_enrichment' "
                    + "AS destination_table FROM investiq_equity_enrichment d "
                    + "WHERE d.source = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM equity_stock_enrichment s "
                    + "WHERE s.enrichment_key = d.cache_key) "
                    + "ORDER BY d.cache_key" + page,
                List.of(LEGACY_ENRICHMENT_SOURCE)
            );
            case FUNDAMENTALS -> new TombstoneQuery(
                "SELECT json_object('symbol', d.provider_symbol) AS source_key_json, "
                    + "json_object('source', d.source, 'provider_symbol', d.provider_symbol) "
                    + "AS destination_key_json, 'investiq_equity_fundamentals' "
                    + "AS destination_table FROM investiq_equity_fundamentals d "
                    + "WHERE d.source = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM equity_fundamentals s "
                    + "WHERE s.symbol = d.provider_symbol) "
                    + "ORDER BY d.provider_symbol" + page,
                List.of(LEGACY_FUNDAMENTALS_SOURCE)
            );
            case HISTORY -> new TombstoneQuery(
                "SELECT json_object('instrument_key', "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp')) "
                    + "AS source_key_json, json_object('instrument_key', h.instrument_key, "
                    + "'source', h.source) AS destination_key_json, "
                    + "'investiq_equity_history' AS destination_table "
                    + "FROM investiq_equity_history h "
                    + "JOIN investiq_instruments i ON i.instrument_key = h.instrument_key "
                    + "WHERE h.source = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM daily_equity_history s WHERE s.instrument_key = "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp')) "
                    + "ORDER BY h.instrument_key" + page,
                List.of(LEGACY_HISTORY_SOURCE)
            );
            case LEASES -> new TombstoneQuery(
                "SELECT json_object('lease_key', substr(d.lease_key, "
                    + "length(?) + 1)) AS source_key_json, "
                    + "json_object('lease_key', d.lease_key) AS destination_key_json, "
                    + "'investiq_job_leases' AS destination_table "
                    + "FROM investiq_job_leases d WHERE d.lease_key LIKE ? "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_pipeline_leases s "
                    + "WHERE s.lease_key = substr(d.lease_key, length(?) + 1)) "
                    + "ORDER BY d.lease_key" + page,
                List.of(
                    LEGACY_LEASE_PREFIX,
                    LEGACY_LEASE_PREFIX + "%",
                    LEGACY_LEASE_PREFIX
                )
            );
            case THESES -> new TombstoneQuery(
                "SELECT json_object('thesis_key', d.legacy_source_key) AS source_key_json, "
                    + "json_object('source', d.source, 'thesis_key', d.thesis_key) "
                    + "AS destination_key_json, 'investiq_ai_theses' AS destination_table "
                    + "FROM investiq_ai_theses d WHERE d.source = ? "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_ai_theses s "
                    + "WHERE s.thesis_key = d.legacy_source_key) "
                    + "ORDER BY d.thesis_key" + page,
                List.of(LEGACY_SOURCE)
            );
            case SCANNER_META -> new TombstoneQuery(
                "SELECT json_object('universe_key', d.universe_key, "
                    + "'publication_id', d.publication_id) AS source_key_json, "
                    + "json_object('universe_key', d.universe_key, "
                    + "'publication_id', d.publication_id) AS destination_key_json, "
                    + "'investiq_equity_publications' AS destination_table "
                    + "FROM investiq_equity_publications d WHERE d.source = ? "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_scanner_meta m "
                    + "WHERE m.universe_key = d.universe_key "
                    + "AND m.active_batch_id = d.publication_id) "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_scanner_features f "
                    + "WHERE f.universe_key = d.universe_key "
                    + "AND f.batch_id = d.publication_id) "
                    + "ORDER BY d.universe_key, d.publication_id" + page,
                List.of(LEGACY_SCANNER_SOURCE)
            );
            case SCANNER_FEATURES -> new TombstoneQuery(
                "SELECT json_object('batch_id', d.publication_id, "
                    + "'universe_key', d.universe_key, 'instrument_key', "
                    + "json_extract(i.provider_ids_json, '$.legacy_gghp')) "
                    + "AS source_key_json, json_object('universe_key', d.universe_key, "
                    + "'publication_id', d.publication_id, 'instrument_key', "
                    + "d.instrument_key, 'calculation_version', d.calculation_version, "
                    + "'configuration_hash', d.configuration_hash) AS destination_key_json, "
                    + "'investiq_equity_decisions' AS destination_table "
                    + "FROM investiq_equity_decisions d "
                    + "JOIN investiq_instruments i ON i.instrument_key = d.instrument_key "
                    + "WHERE d.calculation_version = ? AND d.configuration_hash = ? "
                    + "AND NOT EXISTS (SELECT 1 FROM equity_scanner_features f "
                    + "WHERE f.batch_id = d.publication_id "
                    + "AND f.universe_key = d.universe_key "
                    + "AND f.instrument_key = json_extract(i.provider_ids_json, "
                    + "'$.legacy_gghp')) "
                    + "ORDER BY d.publication_id, d.instrument_key" + page,
                List.of(LEGACY_CALCULATION_VERSION, LEGACY_CONFIGURATION_HASH)
            );
            case PIPELINE_JOBS -> new TombstoneQuery(
                "SELECT json_object('job_key', d.job_key) AS source_key_json, "
                    + "json_object('execution_id', d.execution_id) AS destination_key_json, "
                    + "'investiq_job_executions' AS destination_table "
                    + "FROM investiq_job_executions d WHERE d.source = ? "
                    + "AND d.idempotency_key = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM pipeline_jobs s WHERE s.job_key = d.job_key) "
                    + "ORDER BY d.job_key" + page,
                List.of(LEGACY_SOURCE, LEGACY_JOB_IDEMPOTENCY_KEY)
            );
        };
    }

    private void ensureSafeLegacyValues(JsonNode row, LegacyGghpTable table) {
        inspectSensitiveValues(row, table.tableName());
        for (JsonNode value : row) {
            if (value.isTextual()) {
                String text = value.asText();
                if (text.startsWith("{") || text.startsWith("[")) {
                    try {
                        inspectSensitiveValues(
                            objectMapper.readTree(text),
                            table.tableName()
                        );
                    } catch (JsonProcessingException ignored) {
                        // The table mapper reports malformed JSON without copying it.
                    }
                }
            }
        }
    }

    private void inspectSensitiveValues(JsonNode value, String tableName) {
        if (value.isTextual()) {
            String text = value.asText();
            if (JWT.matcher(text).find()
                || text.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())) {
                throw failure(tableName, "CREDENTIAL_LIKE_DATA_BLOCKED");
            }
            return;
        }
        if (value.isObject()) {
            value.fields().forEachRemaining(entry -> {
                String name = entry.getKey().toLowerCase(Locale.ROOT);
                if (Set.of(
                    "access_token", "refresh_token", "client_secret",
                    "api_secret", "authorization", "auth_token", "password"
                ).contains(name)) {
                    throw failure(tableName, "CREDENTIAL_LIKE_DATA_BLOCKED");
                }
                inspectSensitiveValues(entry.getValue(), tableName);
            });
        } else if (value.isArray()) {
            value.forEach(item -> inspectSensitiveValues(item, tableName));
        }
    }

    private String sourceRowHash(
        LegacyGghpTable table,
        TableSchema schema,
        JsonNode row
    ) {
        StringBuilder canonical = new StringBuilder(table.tableName());
        table.allowedColumns().stream().sorted().forEach(column -> {
            canonical.append(column.length()).append(':').append(column);
            if (!schema.columns().contains(column)) {
                canonical.append('M');
                return;
            }
            JsonNode value = row.get(column);
            if (value == null || value.isNull()) {
                canonical.append('N');
            } else {
                String text = value.asText();
                canonical.append('V').append(text.length()).append(':').append(text);
            }
        });
        return sha256(canonical.toString());
    }

    private ObjectNode sourceKey(LegacyGghpTable table, JsonNode row) {
        ObjectNode key = object();
        for (String column : table.primaryKey()) {
            String value = requiredText(row, column, "NULL_SOURCE_PRIMARY_KEY");
            key.put(column, value);
        }
        return key;
    }

    private int compareKeys(List<String> columns, ObjectNode left, ObjectNode right) {
        for (String column : columns) {
            int compared = left.path(column).asText().compareTo(right.path(column).asText());
            if (compared != 0) {
                return compared;
            }
        }
        return 0;
    }

    private String rollFingerprint(String previous, String rowHash) {
        return sha256(previous + ":" + rowHash);
    }

    private JsonNode parseJson(String value, String tableName, String errorCode) {
        try {
            JsonNode parsed = objectMapper.readTree(value);
            if (parsed == null) {
                throw failure(tableName, errorCode);
            }
            return parsed;
        } catch (JsonProcessingException exception) {
            throw failure(tableName, errorCode);
        }
    }

    private String normalizeExchange(String exchange, String segment, String providerKey) {
        for (String candidate : List.of(
            valueOrEmpty(exchange),
            valueOrEmpty(segment),
            providerKey.toUpperCase(Locale.ROOT)
        )) {
            if (candidate.equals("NSE") || candidate.startsWith("NSE_EQ|")
                || candidate.equals("NSE_EQ")) {
                return "NSE";
            }
            if (candidate.equals("BSE") || candidate.startsWith("BSE_EQ|")
                || candidate.equals("BSE_EQ")) {
                return "BSE";
            }
        }
        throw failure(null, "UNMAPPABLE_EXCHANGE");
    }

    private String micForExchange(String exchange) {
        return switch (exchange) {
            case "NSE" -> "XNSE";
            case "BSE" -> "XBOM";
            default -> throw failure(null, "UNMAPPABLE_EXCHANGE");
        };
    }

    private String tickerFromProviderKey(String providerKey) {
        if (providerKey == null) {
            return "";
        }
        int separator = providerKey.lastIndexOf('|');
        String suffix = separator >= 0 ? providerKey.substring(separator + 1) : providerKey;
        int namespaceSeparator = suffix.lastIndexOf(':');
        return namespaceSeparator >= 0
            ? suffix.substring(namespaceSeparator + 1).trim().toUpperCase(Locale.ROOT)
            : suffix.trim().toUpperCase(Locale.ROOT);
    }

    private String lastCandleTimestamp(JsonNode candles) {
        if (!candles.isArray() || candles.isEmpty()) {
            return null;
        }
        JsonNode last = candles.get(candles.size() - 1);
        if (last.isArray() && !last.isEmpty()) {
            return last.get(0).isNull() ? null : last.get(0).asText();
        }
        return firstText(last, "timestamp", "date", "time");
    }

    private String normalizeJobStatus(String sourceStatus) {
        return switch (sourceStatus.trim().toUpperCase(Locale.ROOT)) {
            case "PENDING", "QUEUED" -> "PENDING";
            case "RUNNING" -> "RUNNING";
            case "COMPLETED", "SUCCEEDED", "SUCCESS" -> "SUCCEEDED";
            case "FAILED", "ERROR" -> "FAILED";
            case "CANCELLED", "CANCELED" -> "CANCELLED";
            default -> throw failure("pipeline_jobs", "UNMAPPED_JOB_STATUS");
        };
    }

    private Object numeric(JsonNode row, String... columns) {
        for (String column : columns) {
            JsonNode value = row.path(column);
            if (!value.isMissingNode() && !value.isNull() && !value.asText().isBlank()) {
                try {
                    double number = Double.parseDouble(value.asText());
                    if (Double.isFinite(number)) {
                        return number;
                    }
                    throw failure(null, "NON_FINITE_LEGACY_NUMBER");
                } catch (NumberFormatException exception) {
                    throw failure(null, "INVALID_LEGACY_NUMBER");
                }
            }
        }
        return null;
    }

    private JsonNode rawValue(JsonNode row, String column) {
        JsonNode value = row.get(column);
        return value == null || value.isNull() ? null : value.deepCopy();
    }

    private Integer integerNullable(JsonNode row, String column) {
        JsonNode value = row.path(column);
        if (value.isMissingNode() || value.isNull() || value.asText().isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.asText());
        } catch (NumberFormatException exception) {
            throw failure(null, "INVALID_LEGACY_INTEGER");
        }
    }

    private int integerOr(JsonNode row, String column, int fallback) {
        Integer value = integerNullable(row, column);
        return value == null ? fallback : value;
    }

    private int requiredInteger(
        JsonNode row,
        String tableName,
        String column,
        String errorCode
    ) {
        String value = requiredText(row, column, errorCode);
        try {
            return new java.math.BigDecimal(value).intValueExact();
        } catch (NumberFormatException | ArithmeticException exception) {
            throw failure(tableName, errorCode);
        }
    }

    private long requiredLong(
        JsonNode row,
        String tableName,
        String column,
        String errorCode
    ) {
        String value = requiredText(row, column, errorCode);
        try {
            return new java.math.BigDecimal(value).longValueExact();
        } catch (NumberFormatException | ArithmeticException exception) {
            throw failure(tableName, errorCode);
        }
    }

    private long longOr(JsonNode row, String column, long fallback) {
        JsonNode value = row.path(column);
        if (value.isMissingNode() || value.isNull() || value.asText().isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.asText());
        } catch (NumberFormatException exception) {
            try {
                return new java.math.BigDecimal(value.asText()).longValueExact();
            } catch (ArithmeticException | NumberFormatException nested) {
                throw failure(null, "INVALID_LEGACY_INTEGER");
            }
        }
    }

    private String firstText(JsonNode row, String... columns) {
        for (String column : columns) {
            String value = text(row, column);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private String requiredText(JsonNode row, String column, String errorCode) {
        String value = text(row, column);
        if (value == null || value.isBlank()) {
            throw failure(null, errorCode);
        }
        return value;
    }

    private String textOr(JsonNode row, String column, String fallback) {
        String value = text(row, column);
        return value == null ? fallback : value;
    }

    private String text(JsonNode row, String column) {
        JsonNode value = row.get(column);
        return value == null || value.isNull() ? null : value.asText();
    }

    private String now() {
        return clock.instant().toString();
    }

    private static String identifier(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw failure(null, "UNSAFE_SQL_IDENTIFIER");
        }
        return "\"" + value + "\"";
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                output.append(String.format(Locale.ROOT, "%02x", item));
            }
            return output.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private ObjectNode object(Object... values) {
        if (values.length % 2 != 0) {
            throw new IllegalArgumentException("Object entries must be key/value pairs.");
        }
        ObjectNode result = objectMapper.createObjectNode();
        for (int index = 0; index < values.length; index += 2) {
            String key = String.valueOf(values[index]);
            Object value = values[index + 1];
            if (value == null) {
                result.putNull(key);
            } else if (value instanceof JsonNode jsonValue) {
                result.set(key, jsonValue.deepCopy());
            } else if (value instanceof String textValue) {
                result.put(key, textValue);
            } else if (value instanceof Integer integerValue) {
                result.put(key, integerValue);
            } else if (value instanceof Long longValue) {
                result.put(key, longValue);
            } else if (value instanceof Double doubleValue) {
                result.put(key, doubleValue);
            } else if (value instanceof Boolean booleanValue) {
                result.put(key, booleanValue);
            } else {
                result.set(key, objectMapper.valueToTree(value));
            }
        }
        return result;
    }

    private void copy(ObjectNode target, String key, JsonNode value) {
        if (value == null || value.isNull()) {
            target.putNull(key);
        } else {
            target.set(key, value.deepCopy());
        }
    }

    private TargetRecord target(
        String destinationTable,
        List<String> primaryKey,
        ObjectNode values,
        boolean insertOnly,
        boolean verifyContentHash
    ) {
        return target(
            destinationTable,
            primaryKey,
            values,
            insertOnly,
            verifyContentHash,
            null,
            List.of()
        );
    }

    private TargetRecord target(
        String destinationTable,
        List<String> primaryKey,
        ObjectNode values,
        boolean insertOnly,
        boolean verifyContentHash,
        String beforeSql,
        List<Object> beforeArguments
    ) {
        List<String> columns = new ArrayList<>();
        values.fieldNames().forEachRemaining(columns::add);
        return new TargetRecord(
            destinationTable,
            columns,
            primaryKey,
            values,
            insertOnly,
            verifyContentHash,
            text(values, "content_hash"),
            beforeSql,
            beforeArguments
        );
    }

    private static List<Object> args(Object... values) {
        List<Object> result = new ArrayList<>(values.length);
        for (Object value : values) {
            result.add(value);
        }
        return result;
    }

    private static boolean safeMigrationId(String value) {
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}");
    }

    private boolean isKnownSourceTable(String value) {
        return java.util.Arrays.stream(LegacyGghpTable.values())
            .anyMatch(table -> table.tableName().equals(value));
    }

    private String safeFailureCode(Throwable failure) {
        if (failure instanceof MigrationFailure migrationFailure) {
            return migrationFailure.code();
        }
        if (failure instanceof IllegalStateException) {
            return "DATABASE_OPERATION_FAILED";
        }
        return "MIGRATION_FAILED";
    }

    private LegacyMigrationReport.TableResult result(
        LegacyGghpTable table,
        String status,
        long rowsRead,
        long rowsVerified,
        long tombstones,
        String fingerprint,
        String validationCode
    ) {
        return new LegacyMigrationReport.TableResult(
            table.tableName(),
            status,
            rowsRead,
            rowsVerified,
            tombstones,
            fingerprint,
            validationCode
        );
    }

    private LegacyMigrationReport report(
        LegacyMigrationProperties.Mode mode,
        String status,
        List<LegacyMigrationReport.TableResult> results
    ) {
        return new LegacyMigrationReport(
            properties.getMigrationId(),
            mode == null ? "UNSPECIFIED" : mode.name(),
            status,
            List.copyOf(results)
        );
    }

    private static MigrationFailure failure(String tableName, String code) {
        return new MigrationFailure(tableName, code, "Migration validation failed.");
    }

    private static String valueOrEmpty(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private record TableSchema(
        Set<String> columns,
        Map<String, String> columnTypes,
        String fingerprint
    ) {
    }

    private record SchemaObject(
        String type,
        String name,
        String definition,
        String canonicalDefinition
    ) {
    }

    private record ActivePublication(
        String publicationId,
        String publishedAt,
        long totalSymbols,
        String statsJson,
        String contentHash
    ) {
    }

    private record TargetRecord(
        String destinationTable,
        List<String> columns,
        List<String> primaryKey,
        ObjectNode values,
        boolean insertOnly,
        boolean verifyContentHash,
        String contentHash,
        String beforeSql,
        List<Object> beforeArguments
    ) {
        private String verificationJson() {
            return values.toString();
        }
    }

    private record Checkpoint(
        ObjectNode lastKey,
        String fingerprint,
        long processedRows,
        Map<String, Long> publicationCounts,
        boolean complete
    ) {
        private static Checkpoint empty(String schemaFingerprint) {
            return new Checkpoint(
                null,
                INITIAL_FINGERPRINT,
                0,
                Map.of(),
                false
            );
        }
    }

    private record PassResult(
        long rowsRead,
        long rowsVerified,
        String fingerprint,
        long processedRows
    ) {
    }

    private static final class TableTotals {
        private long rowsRead;
        private long rowsVerified;
        private long tombstonesDetected;
        private String fingerprint;

        private void add(PassResult pass) {
            rowsRead += pass.rowsRead();
            rowsVerified += pass.rowsVerified();
            fingerprint = pass.fingerprint();
        }
    }

    private record TombstoneQuery(String sql, List<Object> arguments) {
    }

    private static final class MigrationFailure extends RuntimeException {
        private final String tableName;
        private final String code;

        private MigrationFailure(String tableName, String code, String message) {
            super(message);
            this.tableName = tableName;
            this.code = code;
        }

        private String tableName() {
            return tableName;
        }

        private String code() {
            return code;
        }
    }
}
