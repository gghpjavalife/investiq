package com.investiq.marketdata.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class LegacyGghpMigrationServiceTests {
    private static final String V001 =
        "db/turso-migration/V001__investiq_market_data.sql";
    private static final String LONG_DECIMAL =
        "12345678901234567890.123456789";

    @TempDir
    Path temporaryDirectory;

    @Test
    void migrationCannotStartWhileReconciliationOwnsItsSharedLease() {
        ObjectMapper mapper = new ObjectMapper();
        LegacyMigrationProperties properties = new LegacyMigrationProperties();
        properties.setEnabled(true);
        InMemoryJobExecutionRepository leases = new InMemoryJobExecutionRepository();
        String migrationLease = JobExecutionCoordinator.LEGACY_DATA_MIGRATION_JOB_KEY;
        assertThat(leases.tryAcquire(migrationLease, "reconciliation-owner")).isTrue();
        AtomicInteger sqlCalls = new AtomicInteger();
        LegacyGghpMigrationService service = new LegacyGghpMigrationService(
            (sql, arguments) -> {
                sqlCalls.incrementAndGet();
                return mapper.createArrayNode();
            },
            mapper,
            Clock.fixed(Instant.parse("2026-12-25T10:00:00Z"), ZoneOffset.UTC),
            properties,
            leases
        );

        assertThatThrownBy(() -> service.run(LegacyMigrationProperties.Mode.RESUME))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("active reconciliation or migration");
        assertThat(sqlCalls).hasValue(0);

        leases.release(migrationLease, "reconciliation-owner");
    }

    @Test
    void migratesCompleteRowsAndPreservesJsonNullsTimestampsAndDecimalText()
        throws Exception {
        try (Connection connection = openDatabase("complete.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            insertFundamental(
                connection,
                "SYNTHETIC",
                "NSE_EQ|INE000SYN0001",
                "{\"raw_decimal\":\"" + LONG_DECIMAL + "\",\"unknown\":{\"x\":1}}",
                null,
                1_767_000_000.125
            );

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("SUCCEEDED");
            assertThat(tableResult(report, "equity_fundamentals").sourceRowsRead())
                .isEqualTo(2);
            assertThat(scalarString(
                connection,
                "SELECT payload_json FROM investiq_equity_fundamentals "
                    + "WHERE provider_symbol = 'SYNTHETIC'"
            )).isEqualTo(
                "{\"raw_decimal\":\"" + LONG_DECIMAL + "\",\"unknown\":{\"x\":1}}"
            );
            assertThat(scalarString(
                connection,
                "SELECT error FROM investiq_equity_fundamentals "
                    + "WHERE provider_symbol = 'SYNTHETIC'"
            )).isNull();
            assertThat(scalarString(
                connection,
                "SELECT source_updated_at FROM investiq_equity_fundamentals "
                    + "WHERE provider_symbol = 'SYNTHETIC'"
            )).isEqualTo("1767000000.125");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM equity_fundamentals"
            )).isEqualTo(1);

            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE investiq_equity_fundamentals SET payload_json = '{\"tampered\":true}' "
                        + "WHERE provider_symbol = 'SYNTHETIC'"
                );
            }
            LegacyMigrationReport validation = service(connection).run(
                LegacyMigrationProperties.Mode.VALIDATE_ONLY
            );
            assertThat(validation.status()).isEqualTo("BLOCKED");
            assertThat(tableResult(validation, "equity_fundamentals").validationCode())
                .isEqualTo("DESTINATION_CONTENT_MISMATCH");
        }
    }

    @Test
    void supportsEmptyTablesAndExplicitReadOnlyDryRun() throws Exception {
        try (Connection connection = openDatabase("empty.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            LegacyMigrationProperties properties = enabledProperties(
                LegacyMigrationProperties.Mode.DRY_RUN
            );
            LegacyGghpMigrationService dryRun = new LegacyGghpMigrationService(
                new JdbcMigrationSqlClient(connection),
                new ObjectMapper(),
                fixedClock(),
                properties
            );

            LegacyMigrationReport report = dryRun.run(
                LegacyMigrationProperties.Mode.DRY_RUN
            );

            assertThat(report.status()).isEqualTo("DRY_RUN");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_source_sync_state"
            )).isZero();
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isZero();

            LegacyMigrationReport copied = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(copied.status()).isEqualTo("SUCCEEDED");
            assertThat(tableResult(copied, "equity_fundamentals").sourceRowsRead())
                .isZero();
        }
    }

    @Test
    void disabledMigrationDoesNotIssueAnySql() throws Exception {
        try (Connection connection = openDatabase("disabled.sqlite")) {
            CountingClient client = new CountingClient(new JdbcMigrationSqlClient(connection));
            LegacyMigrationProperties properties = new LegacyMigrationProperties();
            LegacyGghpMigrationService migration = new LegacyGghpMigrationService(
                client,
                new ObjectMapper(),
                fixedClock(),
                properties
            );

            LegacyMigrationReport report = migration.run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("BLOCKED");
            assertThat(client.callCount).isZero();
        }
    }

    @Test
    void rejectsSourceSchemasWithoutStablePrimaryKeysAndUnknownFields()
        throws Exception {
        try (Connection connection = openDatabase("duplicate-source.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, false);
            insertFundamental(connection, "DUPLICATE", null, null, null, 1);
            insertFundamental(connection, "DUPLICATE", null, null, null, 2);

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("BLOCKED");
            assertThat(tableResult(report, "equity_fundamentals").validationCode())
                .isEqualTo("SOURCE_PRIMARY_KEY_MISMATCH");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isZero();
        }
    }

    @Test
    void blocksExistingPublicationPointerForAnUnrelatedPublication()
        throws Exception {
        try (Connection connection = openDatabase("publication-pointer-mismatch.sqlite")) {
            initializeDestination(connection);
            createScannerTables(connection);
            insertScannerMeta(connection, "ALL_NSE_BSE", "batch-current", 1);
            insertScannerFeature(
                connection, "batch-current", "ALL_NSE_BSE", "NSE_EQ|INE000SYN0001"
            );
            try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO investiq_equity_publications ("
                    + "universe_key, publication_id, source, published_at, total_symbols, "
                    + "stats_json, is_active, status, content_hash, synced_at"
                    + ") VALUES ('ALL_NSE_BSE', 'unrelated-publication', 'OTHER_SOURCE', "
                    + "'2026-01-02T15:30:00+05:30', 0, '{}', 1, 'READY', 'unrelated-hash', "
                    + "'2026-01-02T15:30:00+05:30')"
            )) {
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO investiq_equity_publication_pointer "
                    + "(universe_key, publication_id, updated_at) "
                    + "VALUES ('ALL_NSE_BSE', 'unrelated-publication', "
                    + "'2026-01-02T15:30:00+05:30')"
            )) {
                statement.executeUpdate();
            }

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("BLOCKED");
            assertThat(tableResult(report, "equity_scanner_meta").validationCode())
                .isEqualTo("DESTINATION_PUBLICATION_POINTER_MISMATCH");
            assertThat(scalarString(
                connection,
                "SELECT publication_id FROM investiq_equity_publication_pointer "
                    + "WHERE universe_key = 'ALL_NSE_BSE'"
            )).isEqualTo("unrelated-publication");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_publications"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_source_sync_state"
            )).isZero();
        }
    }

    @Test
    void blocksDestinationWithMissingOrIncompatibleColumns() throws Exception {
        try (Connection connection = openDatabase("destination-columns.sqlite")) {
            createDestinationWithEquityPricesOverride(
                connection,
                "CREATE TABLE investiq_equity_prices ("
                    + "instrument_key TEXT NOT NULL, source TEXT NOT NULL, "
                    + "quote_timestamp INTEGER NOT NULL, "
                    + "PRIMARY KEY (instrument_key, source))"
            );
            createFundamentalsTable(connection, true);

            assertDestinationSchemaBlocked(connection, "DESTINATION_SCHEMA_INCOMPATIBLE");
        }
    }

    @Test
    void blocksDestinationMissingRequiredForeignKey() throws Exception {
        try (Connection connection = openDatabase("destination-foreign-key.sqlite")) {
            createDestinationWithEquityPricesOverride(
                connection,
                "CREATE TABLE investiq_equity_prices ("
                    + "instrument_key TEXT NOT NULL, source TEXT NOT NULL, "
                    + "quote_timestamp TEXT NOT NULL, last_price_decimal TEXT, "
                    + "change_pct_decimal TEXT, volume_decimal TEXT, "
                    + "quote_payload_json TEXT NOT NULL CHECK "
                    + "(json_valid(quote_payload_json) AND "
                    + "json_type(quote_payload_json) = 'object'), "
                    + "content_hash TEXT, source_version TEXT, synced_at TEXT NOT NULL, "
                    + "PRIMARY KEY (instrument_key, source))"
            );
            createFundamentalsTable(connection, true);

            assertDestinationSchemaBlocked(connection, "DESTINATION_SCHEMA_INCOMPATIBLE");
        }
    }

    @Test
    void blocksDestinationMissingRequiredUniqueConstraint() throws Exception {
        try (Connection connection = openDatabase("destination-unique-constraint.sqlite")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE investiq_job_executions ("
                        + "execution_id TEXT PRIMARY KEY, job_key TEXT NOT NULL, "
                        + "source TEXT NOT NULL, idempotency_key TEXT NOT NULL, "
                        + "status TEXT NOT NULL CHECK (status IN "
                        + "('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')), "
                        + "started_at TEXT NOT NULL, finished_at TEXT, "
                        + "rows_read INTEGER CHECK (rows_read IS NULL OR rows_read >= 0), "
                        + "rows_written INTEGER CHECK "
                        + "(rows_written IS NULL OR rows_written >= 0), "
                        + "checkpoint_before TEXT, checkpoint_after TEXT, error_code TEXT, "
                        + "error_message TEXT, metadata_json TEXT CHECK "
                        + "(metadata_json IS NULL OR (json_valid(metadata_json) AND "
                        + "json_type(metadata_json) = 'object')), content_hash TEXT)"
                );
            }
            initializeDestination(connection);
            createFundamentalsTable(connection, true);

            assertDestinationSchemaBlocked(connection, "DESTINATION_SCHEMA_INCOMPATIBLE");
        }
    }

    @Test
    void blocksDestinationMissingRequiredIndex() throws Exception {
        try (Connection connection = openDatabase("destination-index.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP INDEX idx_investiq_publication_time");
            }

            assertDestinationSchemaBlocked(connection, "DESTINATION_SCHEMA_INCOMPATIBLE");
        }
    }

    @Test
    void blocksDestinationWithMigrationChecksumMismatch() throws Exception {
        try (Connection connection = openDatabase("destination-checksum.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE investiq_schema_migrations SET checksum = 'incorrect' "
                        + "WHERE version = 'V001'"
                );
            }

            assertDestinationSchemaBlocked(
                connection, "DESTINATION_SCHEMA_CHECKSUM_MISMATCH"
            );
        }
    }

    @Test
    void blocksDestinationWithMigrationVersionMismatch() throws Exception {
        try (Connection connection = openDatabase("destination-version.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE investiq_schema_migrations SET version = 'V002' "
                        + "WHERE version = 'V001'"
                );
            }

            assertDestinationSchemaBlocked(
                connection, "DESTINATION_SCHEMA_VERSION_MISMATCH"
            );
        }
    }

    @Test
    void batchesLargeEnrichmentJsonAndDetectsDeletedSourceRowsAsTombstones()
        throws Exception {
        try (Connection connection = openDatabase("large-and-deleted.sqlite")) {
            initializeDestination(connection);
            createEnrichmentTable(connection);
            String payload = "{\"blob\":\"" + "x".repeat(512 * 1024) + "\"}";
            insertEnrichment(connection, "cache-key-1", payload);

            LegacyGghpMigrationService migration = service(connection);
            LegacyMigrationReport first = migration.run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(first.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarString(
                connection,
                "SELECT payload_json FROM investiq_equity_enrichment "
                    + "WHERE cache_key = 'cache-key-1'"
            )).isEqualTo(payload);

            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "DELETE FROM equity_stock_enrichment WHERE enrichment_key = 'cache-key-1'"
                );
            }
            LegacyMigrationProperties validationProperties = enabledProperties(
                LegacyMigrationProperties.Mode.VALIDATE_ONLY
            );
            LegacyMigrationReport validation = new LegacyGghpMigrationService(
                new JdbcMigrationSqlClient(connection),
                new ObjectMapper(),
                fixedClock(),
                validationProperties
            ).run(LegacyMigrationProperties.Mode.VALIDATE_ONLY);
            assertThat(validation.status()).isEqualTo("VALIDATED_WITH_TOMBSTONES");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_migration_tombstones"
            )).isZero();

            LegacyMigrationReport second = migration.run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(second.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_migration_tombstones "
                    + "WHERE source_table = 'equity_stock_enrichment'"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_enrichment "
                    + "WHERE cache_key = 'cache-key-1'"
            )).isEqualTo(1);
        }
    }

    @Test
    void resumesAfterFailureMidBatchAndSkipsUnchangedWrites() throws Exception {
        try (Connection connection = openDatabase("resume.sqlite")) {
            initializeDestination(connection);
            createFundamentalsTable(connection, true);
            insertFundamental(connection, "AAA", "NSE_EQ|INE000SYN0001", null, null, 1);
            insertFundamental(connection, "BBB", "NSE_EQ|INE000SYN0002", null, null, 2);
            insertFundamental(connection, "CCC", "NSE_EQ|INE000SYN0003", null, null, 3);

            JdbcMigrationSqlClient jdbc = new JdbcMigrationSqlClient(connection);
            FailingOnceClient failing = new FailingOnceClient(
                jdbc,
                "INSERT INTO \"investiq_equity_fundamentals\""
            );
            LegacyGghpMigrationService interrupted = service(failing);
            LegacyMigrationReport failed = interrupted.run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(failed.status()).isEqualTo("BLOCKED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_instruments"
            )).isEqualTo(2);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_source_sync_state "
                    + "WHERE dataset = 'legacy-migration:base:equity_fundamentals' "
                    + "AND status = 'FAILED'"
            )).isEqualTo(1);

            LegacyMigrationReport resumed = service(jdbc).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(resumed.status())
                .as("resume report: %s", resumed)
                .isEqualTo("SUCCEEDED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isEqualTo(3);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_source_sync_state "
                    + "WHERE source = 'LEGACY_GGHP_MIGRATION' "
                    + "AND status = 'SUCCEEDED'"
            )).isGreaterThanOrEqualTo(2);

            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE investiq_test_destination_updates (count INTEGER NOT NULL)"
                );
                statement.execute("INSERT INTO investiq_test_destination_updates VALUES (0)");
                statement.execute(
                    "CREATE TRIGGER count_fundamentals_update "
                        + "AFTER UPDATE ON investiq_equity_fundamentals "
                        + "BEGIN UPDATE investiq_test_destination_updates "
                        + "SET count = count + 1; END"
                );
            }
            LegacyMigrationReport repeated = service(jdbc).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(repeated.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isEqualTo(3);
            assertThat(scalarLong(
                connection,
                "SELECT count FROM investiq_test_destination_updates"
            )).isZero();

            insertFundamental(connection, "DDD", null, "{\"new\":true}", null, 4);
            LegacyMigrationReport newRecord = service(jdbc).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(newRecord.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isEqualTo(4);

            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE equity_fundamentals SET data_json = '{\"changed\":true}', "
                        + "updated_at = 4 WHERE symbol = 'AAA'"
                );
            }
            LegacyMigrationReport changed = service(jdbc).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(changed.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarString(
                connection,
                "SELECT payload_json FROM investiq_equity_fundamentals "
                    + "WHERE provider_symbol = 'AAA'"
            )).isEqualTo("{\"changed\":true}");
        }
    }

    @Test
    void malformedJsonBlocksTheBatchWithoutChangingLegacyData() throws Exception {
        try (Connection connection = openDatabase("malformed.sqlite")) {
            initializeDestination(connection);
            createEnrichmentTable(connection);
            insertEnrichment(connection, "bad-json", "{malformed");

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("BLOCKED");
            assertThat(tableResult(report, "equity_stock_enrichment").validationCode())
                .isEqualTo("INVALID_ENRICHMENT_JSON");
            assertThat(scalarString(
                connection,
                "SELECT enrichment_json FROM equity_stock_enrichment "
                    + "WHERE enrichment_key = 'bad-json'"
            )).isEqualTo("{malformed");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_enrichment"
            )).isZero();
        }
    }

    @Test
    void rejectsUnknownLegacyColumnsBeforeWritingAnything() throws Exception {
        try (Connection connection = openDatabase("unknown-column.sqlite")) {
            initializeDestination(connection);
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE equity_stock_enrichment ("
                        + "enrichment_key TEXT PRIMARY KEY, enrichment_json TEXT NOT NULL, "
                        + "fetched_at REAL NOT NULL, provider_secret TEXT)"
                );
                statement.execute(
                    "INSERT INTO equity_stock_enrichment VALUES ('key', '{}', 1, 'synthetic')"
                );
            }

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("BLOCKED");
            assertThat(tableResult(report, "equity_stock_enrichment").validationCode())
                .isEqualTo("UNMAPPED_SOURCE_COLUMN");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_enrichment"
            )).isZero();
        }
    }

    @Test
    void validatesMultiplePublicationsAndRetainsExactHistoryInOneRow()
        throws Exception {
        try (Connection connection = openDatabase("scanner-history.sqlite")) {
            initializeDestination(connection);
            createScannerTables(connection);
            insertScannerMeta(connection, "ALL_NSE_BSE", "batch-current", 1);
            insertScannerFeature(
                connection, "batch-old", "ALL_NSE_BSE", "NSE_EQ|INE000SYN0001"
            );
            insertScannerFeature(
                connection, "batch-current", "ALL_NSE_BSE", "NSE_EQ|INE000SYN0001"
            );
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE daily_equity_history ("
                        + "instrument_key TEXT PRIMARY KEY, candles_json TEXT NOT NULL, "
                        + "last_synced_date TEXT, bar_count INTEGER NOT NULL, "
                        + "updated_at REAL NOT NULL)"
                );
                statement.execute(
                    "INSERT INTO daily_equity_history VALUES ("
                        + "'NSE_EQ|INE000SYN0001', "
                        + "'[[\"2025-12-31\",1,2,1,2,3],[\"2026-01-02\",2,3,1,2,4]]', "
                        + "'2026-01-02', 2, 1767000000.125)"
                );
            }

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarString(
                connection,
                "SELECT publication_id FROM investiq_equity_publication_pointer "
                    + "WHERE universe_key = 'ALL_NSE_BSE'"
            )).isEqualTo("batch-current");
            assertThat(scalarString(
                connection,
                "SELECT status FROM investiq_equity_publications "
                    + "WHERE universe_key = 'ALL_NSE_BSE' "
                    + "AND publication_id = 'batch-current'"
            )).isEqualTo("READY");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_publications "
                    + "WHERE universe_key = 'ALL_NSE_BSE'"
            )).isEqualTo(2);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_decisions"
            )).isEqualTo(2);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_summary "
                    + "WHERE publication_id = 'batch-current'"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_history "
                    + "WHERE source = 'LEGACY_GGHP_UPSTOX'"
            )).isEqualTo(1);
            assertThat(scalarString(
                connection,
                "SELECT candles_json FROM investiq_equity_history "
                    + "WHERE source = 'LEGACY_GGHP_UPSTOX'"
            )).isEqualTo(
                "[[\"2025-12-31\",1,2,1,2,3],[\"2026-01-02\",2,3,1,2,4]]"
            );

            LegacyMigrationReport retry = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(retry.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarString(
                connection,
                "SELECT publication_id FROM investiq_equity_publication_pointer "
                    + "WHERE universe_key = 'ALL_NSE_BSE'"
            )).isEqualTo("batch-current");
        }
    }

    @Test
    void mapsAllLegacyTablesWithoutDiscardingNestedUniverseMacroOrJobFields()
        throws Exception {
        try (Connection connection = openDatabase("all-legacy-tables.sqlite")) {
            initializeDestination(connection);
            createAllLegacyTables(connection);
            String snapshot =
                "{\"server_epoch\":1767000000,\"updated_at\":1767000000,"
                    + "\"universe_updated_at\":1767000000,\"macro_updated_at\":1767000000,"
                    + "\"universe\":[{\"symbol\":\"SYNTHETIC\","
                    + "\"trading_symbol\":\"SYNTHETIC\",\"name\":\"Synthetic Inc\","
                    + "\"segment\":\"NSE_EQ\",\"instrument_key\":\"NSE_EQ|INE000SYN0001\","
                    + "\"isin\":\"INE000SYN0001\",\"is_fno\":false}],"
                    + "\"macro\":{\"NIFTY50\":{\"close\":123.45}}}";
            try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO equity_universe VALUES (?, ?, ?)"
            )) {
                statement.setString(1, "bootstrap:market_data");
                statement.setString(2, snapshot);
                statement.setDouble(3, 1767000000.125);
                statement.executeUpdate();
            }
            insertFundamental(
                connection,
                "SYNTHETIC",
                "NSE_EQ|INE000SYN0001",
                "{\"financials\":{\"revenue\":\"" + LONG_DECIMAL + "\"}}",
                null,
                1767000000.125
            );
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE equity_fundamentals SET status = NULL, attempts = NULL "
                        + "WHERE symbol = 'SYNTHETIC'"
                );
            }
            insertEnrichment(connection, "SYNTHETIC|context", "{\"news\":[]}");
            insertScannerMeta(connection, "ALL_NSE_BSE", "batch-current", 1);
            insertScannerFeature(
                connection, "batch-old", "ALL_NSE_BSE", "NSE_EQ|INE000SYN0001"
            );
            insertScannerFeature(
                connection, "batch-current", "ALL_NSE_BSE", "NSE_EQ|INE000SYN0001"
            );

            LegacyMigrationReport report = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );

            assertThat(report.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarString(
                connection,
                "SELECT payload_json FROM investiq_universe_snapshots "
                    + "WHERE universe_key = 'bootstrap:market_data'"
            )).isEqualTo(snapshot);
            assertThat(scalarString(
                connection,
                "SELECT json_extract(provider_ids_json, '$.legacy_gghp') "
                    + "FROM investiq_instruments WHERE identity_source = 'LEGACY_GGHP'"
            )).isEqualTo("NSE_EQ|INE000SYN0001");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_prices"
            )).isZero();
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_market_context"
            )).isZero();
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_history"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_enrichment"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_ai_theses "
                    + "WHERE source = 'LEGACY_GGHP'"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_job_leases "
                    + "WHERE lease_key = 'LEGACY_GGHP|stage-1'"
            )).isEqualTo(1);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_job_executions "
                    + "WHERE job_key = 'legacy-stage-0' AND source = 'LEGACY_GGHP'"
            )).isEqualTo(1);
            assertThat(scalarString(
                connection,
                "SELECT json_extract(metadata_json, '$.status') "
                    + "FROM investiq_job_executions WHERE job_key = 'legacy-stage-0'"
            )).isEqualTo("COMPLETED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_decisions"
            )).isEqualTo(2);
            assertThat(scalarString(
                connection,
                "SELECT last_price_decimal FROM investiq_equity_summary "
                    + "WHERE publication_id = 'batch-current'"
            )).isEqualTo("123.45");
            assertThat(scalarString(
                connection,
                "SELECT json_extract(legacy_source_row_json, '$.instrument_key') "
                    + "FROM investiq_equity_decisions "
                    + "WHERE publication_id = 'batch-current'"
            )).isEqualTo("NSE_EQ|INE000SYN0001");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_fundamentals "
                    + "WHERE status IS NULL AND attempts IS NULL"
            )).isEqualTo(1);

            String snapshotWithoutListing = snapshot.replace(
                "\"universe\":[{\"symbol\":\"SYNTHETIC\","
                    + "\"trading_symbol\":\"SYNTHETIC\",\"name\":\"Synthetic Inc\","
                    + "\"segment\":\"NSE_EQ\",\"instrument_key\":\"NSE_EQ|INE000SYN0001\","
                    + "\"isin\":\"INE000SYN0001\",\"is_fno\":false}]",
                "\"universe\":[]"
            );
            try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE equity_universe SET universe_snapshot_json = ? "
                    + "WHERE selection_key = 'bootstrap:market_data'"
            )) {
                statement.setString(1, snapshotWithoutListing);
                statement.executeUpdate();
            }
            LegacyMigrationReport catchup = service(connection).run(
                LegacyMigrationProperties.Mode.RESUME
            );
            assertThat(catchup.status()).isEqualTo("SUCCEEDED");
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_migration_tombstones "
                    + "WHERE source_table = 'equity_universe' "
                    + "AND destination_table = 'investiq_instruments'"
            )).isEqualTo(1);
        }
    }

    private void createAllLegacyTables(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE TABLE equity_universe (selection_key TEXT PRIMARY KEY, "
                    + "universe_snapshot_json TEXT NOT NULL, updated_at REAL NOT NULL)"
            );
            statement.execute(
                "CREATE TABLE daily_equity_history (instrument_key TEXT PRIMARY KEY, "
                    + "candles_json TEXT NOT NULL, last_synced_date TEXT, "
                    + "bar_count INTEGER NOT NULL, updated_at REAL NOT NULL)"
            );
            statement.execute(
                "INSERT INTO daily_equity_history VALUES ("
                    + "'NSE_EQ|INE000SYN0001', "
                    + "'[[\"2025-12-31\",1,2,1,2,3],[\"2026-01-02\",2,3,1,2,4]]', "
                    + "'2026-01-02', 2, 1767000000.125)"
            );
            statement.execute(
                "CREATE TABLE equity_pipeline_leases ("
                    + "lease_key TEXT PRIMARY KEY, owner TEXT NOT NULL, expires_at REAL NOT NULL)"
            );
            statement.execute(
                "INSERT INTO equity_pipeline_leases VALUES ('stage-1', 'worker-1', 1767003600.0)"
            );
            statement.execute(
                "CREATE TABLE equity_ai_theses ("
                    + "thesis_key TEXT PRIMARY KEY, instrument_key TEXT NOT NULL, "
                    + "thesis_json TEXT NOT NULL, created_at REAL NOT NULL)"
            );
            statement.execute(
                "INSERT INTO equity_ai_theses VALUES ("
                    + "'thesis-1', 'NSE_EQ|INE000SYN0001', "
                    + "'{\"summary\":\"synthetic\"}', 1767000000.125)"
            );
            statement.execute(
                "CREATE TABLE pipeline_jobs ("
                    + "job_key TEXT PRIMARY KEY, owner TEXT NOT NULL, status TEXT NOT NULL, "
                    + "started_at TEXT NOT NULL, updated_at TEXT NOT NULL, "
                    + "finished_at TEXT, error TEXT)"
            );
            statement.execute(
                "INSERT INTO pipeline_jobs VALUES ('legacy-stage-0', 'worker-1', "
                    + "'COMPLETED', '2026-01-02T09:00:00Z', '2026-01-02T09:05:00Z', "
                    + "'2026-01-02T09:05:00Z', NULL)"
            );
        }
        createFundamentalsTable(connection, true);
        createEnrichmentTable(connection);
        createScannerTables(connection);
    }

    private LegacyGghpMigrationService service(Connection connection) {
        return service(new JdbcMigrationSqlClient(connection));
    }

    private LegacyGghpMigrationService service(MigrationSqlClient client) {
        return new LegacyGghpMigrationService(
            client,
            new ObjectMapper(),
            fixedClock(),
            enabledProperties(LegacyMigrationProperties.Mode.RESUME)
        );
    }

    private LegacyMigrationProperties enabledProperties(
        LegacyMigrationProperties.Mode mode
    ) {
        LegacyMigrationProperties properties = new LegacyMigrationProperties();
        properties.setEnabled(true);
        properties.setMode(mode);
        properties.setBatchSize(2);
        properties.setMaxBatchBytes(4 * 1024 * 1024);
        return properties;
    }

    private Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-01-03T00:00:00Z"), ZoneOffset.UTC);
    }

    private Connection openDatabase(String name) throws SQLException {
        Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve(name)
        );
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
        }
        return connection;
    }

    private void initializeDestination(Connection connection) {
        ScriptUtils.executeSqlScript(connection, new ClassPathResource(V001));
    }

    private void createDestinationWithEquityPricesOverride(
        Connection connection,
        String createTableSql
    ) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(createTableSql);
        }
        initializeDestination(connection);
    }

    private void assertDestinationSchemaBlocked(
        Connection connection,
        String validationCode
    ) throws SQLException {
        LegacyMigrationReport report = service(connection).run(
            LegacyMigrationProperties.Mode.RESUME
        );
        assertThat(report.status()).isEqualTo("BLOCKED");
        assertThat(report.tables())
            .anySatisfy(table -> assertThat(table.validationCode()).isEqualTo(validationCode));
        assertThat(scalarLong(
            connection,
            "SELECT COUNT(*) FROM investiq_source_sync_state"
        )).isZero();
    }

    private void createFundamentalsTable(Connection connection, boolean primaryKey)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE TABLE equity_fundamentals ("
                    + "symbol TEXT " + (primaryKey ? "PRIMARY KEY" : "") + ", "
                    + "instrument_key TEXT, status TEXT, "
                    + "attempts INTEGER DEFAULT 0, retry_after REAL, "
                    + "last_updated REAL, data_json TEXT, error TEXT, "
                    + "lease_until REAL, lease_owner TEXT, updated_at REAL NOT NULL)"
            );
        }
    }

    private void insertFundamental(
        Connection connection,
        String symbol,
        String instrumentKey,
        String dataJson,
        String error,
        double updatedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO equity_fundamentals ("
                + "symbol,instrument_key,status,attempts,retry_after,last_updated,"
                + "data_json,error,lease_until,lease_owner,updated_at"
                + ") VALUES (?, ?, 'PENDING', 0, NULL, ?, ?, ?, NULL, NULL, ?)"
        )) {
            statement.setString(1, symbol);
            statement.setString(2, instrumentKey);
            statement.setDouble(3, updatedAt);
            statement.setString(4, dataJson);
            statement.setString(5, error);
            statement.setDouble(6, updatedAt);
            statement.executeUpdate();
        }
    }

    private void createEnrichmentTable(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE TABLE equity_stock_enrichment ("
                    + "enrichment_key TEXT PRIMARY KEY, enrichment_json TEXT NOT NULL, "
                    + "fetched_at REAL NOT NULL)"
            );
        }
    }

    private void insertEnrichment(Connection connection, String key, String payload)
        throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO equity_stock_enrichment VALUES (?, ?, ?)"
        )) {
            statement.setString(1, key);
            statement.setString(2, payload);
            statement.setDouble(3, 1767000000.125);
            statement.executeUpdate();
        }
    }

    private void createScannerTables(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "CREATE TABLE equity_scanner_meta ("
                    + "universe_key TEXT PRIMARY KEY, active_batch_id TEXT NOT NULL, "
                    + "published_at_ist TEXT NOT NULL, total_symbols INTEGER NOT NULL, "
                    + "stats_json TEXT NOT NULL)"
            );
            statement.execute(
                "CREATE TABLE equity_scanner_features ("
                    + "batch_id TEXT NOT NULL, universe_key TEXT NOT NULL, "
                    + "instrument_key TEXT NOT NULL, ticker TEXT NOT NULL, exchange TEXT, "
                    + "sector TEXT, is_fno INTEGER NOT NULL DEFAULT 0, ltp REAL, "
                    + "change_pct REAL, spread_pct REAL, volume REAL, turnover_20d REAL, "
                    + "adx_14 REAL, choppiness_14 REAL, piotroski_f REAL, altman_z REAL, "
                    + "promoter_pledge_pct REAL, positive_checks INTEGER, horizon_tag TEXT, "
                    + "return_1d_pct REAL, return_1m_pct REAL, return_3m_pct REAL, "
                    + "is_locked INTEGER NOT NULL DEFAULT 0, row_payload_json TEXT NOT NULL, "
                    + "updated_at TEXT NOT NULL, PRIMARY KEY(batch_id,instrument_key))"
            );
        }
    }

    private void insertScannerMeta(
        Connection connection,
        String universe,
        String batch,
        int total
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO equity_scanner_meta VALUES (?, ?, ?, ?, '{}')"
        )) {
            statement.setString(1, universe);
            statement.setString(2, batch);
            statement.setString(3, "2026-01-02T15:30:00+05:30");
            statement.setInt(4, total);
            statement.executeUpdate();
        }
    }

    private void insertScannerFeature(
        Connection connection,
        String batch,
        String universe,
        String instrumentKey
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO equity_scanner_features ("
                + "batch_id,universe_key,instrument_key,ticker,exchange,sector,is_fno,"
                + "ltp,change_pct,spread_pct,volume,turnover_20d,adx_14,choppiness_14,"
                + "piotroski_f,altman_z,promoter_pledge_pct,positive_checks,horizon_tag,"
                + "return_1d_pct,return_1m_pct,return_3m_pct,is_locked,row_payload_json,updated_at"
                + ") VALUES (?, ?, ?, 'SYNTHETIC', 'NSE', 'Test', 0, 123.45, 1.2, "
                + "0.1, 10, 100, 20, 40, 7, 3, 0, 3, 'SWING', 1, 2, 3, 0, "
                + "'{\"score\":75,\"verdict\":\"BUY\",\"stage2_passed\":1}', ?)"
        )) {
            statement.setString(1, batch);
            statement.setString(2, universe);
            statement.setString(3, instrumentKey);
            statement.setString(4, "2026-01-02T15:30:00+05:30");
            statement.executeUpdate();
        }
    }

    private LegacyMigrationReport.TableResult tableResult(
        LegacyMigrationReport report,
        String tableName
    ) {
        return report.tables().stream()
            .filter(table -> table.sourceTable().equals(tableName))
            .findFirst()
            .orElseThrow();
    }

    private long scalarLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getLong(1);
        }
    }

    private String scalarString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static final class FailingOnceClient implements MigrationSqlClient {
        private final MigrationSqlClient delegate;
        private final String failingSqlPrefix;
        private boolean failed;

        private FailingOnceClient(MigrationSqlClient delegate, String failingSqlPrefix) {
            this.delegate = delegate;
            this.failingSqlPrefix = failingSqlPrefix;
        }

        @Override
        public JsonNode execute(String sql, List<Object> arguments) {
            if (!failed && sql.startsWith(failingSqlPrefix)) {
                failed = true;
                throw new IllegalStateException("synthetic write failure");
            }
            return delegate.execute(sql, arguments);
        }
    }

    private static final class CountingClient implements MigrationSqlClient {
        private final MigrationSqlClient delegate;
        private long callCount;

        private CountingClient(MigrationSqlClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public JsonNode execute(String sql, List<Object> arguments) {
            callCount++;
            return delegate.execute(sql, arguments);
        }
    }

    private static final class JdbcMigrationSqlClient implements MigrationSqlClient {
        private final Connection connection;
        private final ObjectMapper objectMapper = new ObjectMapper();

        private JdbcMigrationSqlClient(Connection connection) {
            this.connection = connection;
        }

        @Override
        public JsonNode execute(String sql, List<Object> arguments) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < arguments.size(); index++) {
                    statement.setObject(index + 1, arguments.get(index));
                }
                boolean hasResult = statement.execute();
                if (!hasResult) {
                    return objectMapper.createArrayNode();
                }
                try (ResultSet rows = statement.getResultSet()) {
                    ArrayList<String> names = new ArrayList<>();
                    for (int index = 1; index <= rows.getMetaData().getColumnCount(); index++) {
                        names.add(rows.getMetaData().getColumnLabel(index));
                    }
                    var result = objectMapper.createArrayNode();
                    while (rows.next()) {
                        var row = objectMapper.createObjectNode();
                        for (int index = 1; index <= names.size(); index++) {
                            Object value = rows.getObject(index);
                            if (value == null) {
                                row.putNull(names.get(index - 1));
                            } else {
                                row.set(
                                    names.get(index - 1),
                                    objectMapper.valueToTree(value)
                                );
                            }
                        }
                        result.add(row);
                    }
                    return result;
                }
            } catch (SQLException exception) {
                throw new IllegalStateException("Synthetic SQLite migration SQL failed.", exception);
            }
        }
    }
}
