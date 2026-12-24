package com.investiq.marketdata.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class InvestiqTursoSchemaMigrationTests {
    private static final String MIGRATION =
        "db/turso-migration/V001__investiq_market_data.sql";

    @TempDir
    Path temporaryDirectory;

    @Test
    void migrationIsRepeatableAndLeavesLegacyTablesUntouched() throws Exception {
        Path database = temporaryDirectory.resolve("schema-repeatability.sqlite");
        try (Connection connection = openDatabase(database)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TABLE daily_equity_history ("
                        + "instrument_key TEXT PRIMARY KEY, candles_json TEXT NOT NULL, "
                        + "updated_at TEXT NOT NULL)"
                );
                statement.execute(
                    "INSERT INTO daily_equity_history VALUES "
                        + "('NSE_EQ|SYNTHETIC', '[{\"date\":\"2026-01-02\"}]', "
                        + "'2026-01-02T15:30:00+05:30')"
                );
            }

            applyMigration(connection);
            applyMigration(connection);

            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM sqlite_master "
                    + "WHERE type = 'table' AND name LIKE 'investiq_%'"
            )).isEqualTo(17);
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_schema_migrations WHERE version = 'V001'"
            )).isEqualTo(1);
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery(
                     "SELECT candles_json, updated_at FROM daily_equity_history "
                         + "WHERE instrument_key = 'NSE_EQ|SYNTHETIC'"
                 )) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("candles_json"))
                    .isEqualTo("[{\"date\":\"2026-01-02\"}]");
                assertThat(result.getString("updated_at"))
                    .isEqualTo("2026-01-02T15:30:00+05:30");
            }
        }
    }

    @Test
    void preservesExactJsonAndDecimalValuesAndUsesBoundedIndexedLookups()
        throws Exception {
        Path database = temporaryDirectory.resolve("schema-integrity.sqlite");
        try (Connection connection = openDatabase(database)) {
            applyMigration(connection);
            insertInstrument(connection);

            String sourceTimestamp = "2026-01-02T15:30:00.123+05:30";
            String price = "12345678901234567890.123456789";
            String candles =
                "[[\"2025-12-31T09:15:00+05:30\","
                    + price + ",\"12345678901234567891.123456789\","
                    + "\"12345678901234567889.123456789\","
                    + price + ",\"12345678901234567890\"],"
                    + "[\"2026-01-02T09:15:00+05:30\","
                    + price + ",\"12345678901234567891.123456789\","
                    + "\"12345678901234567889.123456789\","
                    + price + ",\"12345678901234567890\"]]";
            try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO investiq_equity_history ("
                    + "instrument_key, source, candles_json, "
                    + "last_synced_date, latest_candle_at, bar_count, "
                    + "content_hash, source_updated_at, synced_at"
                    + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
            )) {
                statement.setString(1, "XNSE|ISIN:INE000SYN0001");
                statement.setString(2, "UPSTOX");
                statement.setString(3, candles);
                statement.setString(4, "2026-01-02");
                statement.setString(5, "2026-01-02T09:15:00+05:30");
                statement.setInt(6, 2);
                statement.setString(7, "history-hash-1");
                statement.setString(8, sourceTimestamp);
                statement.setString(9, "2026-01-03T00:00:00Z");
                statement.executeUpdate();
            }

            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery(
                     "SELECT candles_json, source_updated_at "
                         + "FROM investiq_equity_history "
                         + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001'"
                 )) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("candles_json")).isEqualTo(candles);
                assertThat(result.getString("source_updated_at"))
                    .isEqualTo(sourceTimestamp);
            }
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_history "
                    + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001' "
                    + "AND source = 'UPSTOX'"
            )).isEqualTo(1);
            assertThatThrownBy(() -> insertDuplicateHistory(connection))
                .isInstanceOf(SQLException.class);

            upsertPrice(connection, "UPSTOX", price, sourceTimestamp, "price-hash-1");
            assertThat(upsertPrice(
                connection,
                "UPSTOX",
                "999.99",
                "2026-01-04T00:00:00Z",
                "price-hash-1"
            )).isZero();
            upsertPrice(
                connection,
                "SECONDARY_SOURCE",
                "987.65",
                "2026-01-04T00:00:00Z",
                "price-hash-2"
            );
            assertThat(scalarLong(
                connection,
                "SELECT COUNT(*) FROM investiq_equity_prices "
                    + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001'"
            )).isEqualTo(2);
            assertThat(scalarString(
                connection,
                "SELECT last_price_decimal FROM investiq_equity_prices "
                    + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001' "
                    + "AND source = 'UPSTOX'"
            )).isEqualTo(price);
            assertThat(scalarString(
                connection,
                "SELECT quote_timestamp FROM investiq_equity_prices "
                    + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001' "
                    + "AND source = 'UPSTOX'"
            )).isEqualTo(sourceTimestamp);
            assertThat(scalarString(
                connection,
                "SELECT candles_json FROM investiq_equity_history "
                    + "WHERE instrument_key = 'XNSE|ISIN:INE000SYN0001' "
                    + "AND source = 'UPSTOX'"
            )).isEqualTo(candles);

            assertThatThrownBy(() -> insertInvalidHistoryJson(connection))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertInstrument(connection))
                .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insertPriceForMissingInstrument(connection))
                .isInstanceOf(SQLException.class);

            String queryPlan = explain(
                connection,
                "EXPLAIN QUERY PLAN SELECT instrument_key "
                    + "FROM investiq_equity_summary "
                    + "WHERE universe_key = 'ALL' AND mic = 'XNSE' "
                    + "AND stage2_passed = 1 AND horizon = 'SWING' "
                    + "ORDER BY score DESC"
            );
            assertThat(queryPlan).contains("idx_investiq_summary_listing");
        }
    }

    private static Connection openDatabase(Path database) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
        }
        return connection;
    }

    private static void applyMigration(Connection connection) {
        ScriptUtils.executeSqlScript(connection, new ClassPathResource(MIGRATION));
    }

    private static void insertInstrument(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, "
                + "identity_source, provider_ids_json, synced_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
        )) {
            statement.setString(1, "XNSE|ISIN:INE000SYN0001");
            statement.setString(2, "XNSE");
            statement.setString(3, "NSE");
            statement.setString(4, "MIC_ISIN");
            statement.setString(5, "SYNTHETIC");
            statement.setString(6, "TEST_FIXTURE");
            statement.setString(
                7,
                "{\"upstox\":\"NSE_EQ|INE000SYN0001\",\"nse\":\"INE000SYN0001\"}"
            );
            statement.setString(8, "2026-01-02T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private static int upsertPrice(
        Connection connection,
        String source,
        String price,
        String timestamp,
        String hash
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_equity_prices ("
                + "instrument_key, source, quote_timestamp, last_price_decimal, "
                + "quote_payload_json, content_hash, synced_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT(instrument_key, source) DO UPDATE SET "
                + "quote_timestamp = excluded.quote_timestamp, "
                + "last_price_decimal = excluded.last_price_decimal, "
                + "quote_payload_json = excluded.quote_payload_json, "
                + "content_hash = excluded.content_hash, "
                + "synced_at = excluded.synced_at "
                + "WHERE excluded.content_hash IS NOT "
                + "investiq_equity_prices.content_hash"
        )) {
            statement.setString(1, "XNSE|ISIN:INE000SYN0001");
            statement.setString(2, source);
            statement.setString(3, timestamp);
            statement.setString(4, price);
            statement.setString(5, "{\"last_price\":\"" + price + "\"}");
            statement.setString(6, hash);
            statement.setString(7, timestamp);
            return statement.executeUpdate();
        }
    }

    private static void insertInvalidHistoryJson(Connection connection)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "INSERT INTO investiq_equity_history ("
                    + "instrument_key, source, candles_json, bar_count, "
                    + "synced_at"
                    + ") VALUES ('XNSE|ISIN:INE000SYN0001', 'BAD_JSON', "
                    + "'not-json', 0, '2026-01-03T00:00:00Z')"
            );
        }
    }

    private static void insertDuplicateHistory(Connection connection)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "INSERT INTO investiq_equity_history ("
                    + "instrument_key, source, candles_json, bar_count, synced_at"
                    + ") VALUES ('XNSE|ISIN:INE000SYN0001', 'UPSTOX', '[]', "
                    + "0, '2026-01-03T00:00:00Z')"
            );
        }
    }

    private static void insertPriceForMissingInstrument(Connection connection)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(
                "INSERT INTO investiq_equity_prices ("
                    + "instrument_key, source, quote_timestamp, quote_payload_json, "
                    + "synced_at"
                    + ") VALUES ('XNSE|ISIN:MISSING', 'UPSTOX', "
                    + "'2026-01-02T00:00:00Z', '{}', '2026-01-02T00:00:00Z')"
            );
        }
    }

    private static long scalarLong(Connection connection, String sql)
        throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getLong(1);
        }
    }

    private static String scalarString(Connection connection, String sql)
        throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static String explain(Connection connection, String sql)
        throws SQLException {
        StringBuilder details = new StringBuilder();
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                details.append(result.getString(4)).append('\n');
            }
        }
        return details.toString();
    }
}
