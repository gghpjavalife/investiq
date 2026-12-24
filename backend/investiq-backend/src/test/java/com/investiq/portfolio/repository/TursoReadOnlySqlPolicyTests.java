package com.investiq.portfolio.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TursoReadOnlySqlPolicyTests {
    @Test
    void allowsSelectAndReadOnlyCteQueries() {
        assertThat(TursoReadOnlySqlPolicy.allows("SELECT 1")).isTrue();
        assertThat(TursoReadOnlySqlPolicy.allows(
            "/* comment */ WITH candles AS (SELECT 1 AS value) SELECT value FROM candles"
        )).isTrue();
        assertThat(TursoReadOnlySqlPolicy.allows("SELECT 1; -- trailing comment")).isTrue();
    }

    @Test
    void allowsOnlyReadOnlyMetadataPragmas() {
        assertThat(TursoReadOnlySqlPolicy.allows("PRAGMA page_count")).isTrue();
        assertThat(TursoReadOnlySqlPolicy.allows("PRAGMA main.table_info('investiq_instruments')"))
            .isTrue();
        assertThat(TursoReadOnlySqlPolicy.allows("PRAGMA journal_mode")).isFalse();
        assertThat(TursoReadOnlySqlPolicy.allows("PRAGMA user_version = 2")).isFalse();
    }

    @Test
    void rejectsMutationTransactionAndMultiStatementSql() {
        List<String> rejected = List.of(
            "INSERT INTO t VALUES (1)",
            "UPDATE t SET value = 1",
            "DELETE FROM t",
            "CREATE TABLE t (value INTEGER)",
            "ALTER TABLE t ADD COLUMN value INTEGER",
            "DROP TABLE t",
            "REPLACE INTO t VALUES (1)",
            "VACUUM",
            "BEGIN",
            "COMMIT",
            "ROLLBACK",
            "SAVEPOINT s",
            "RELEASE s",
            "END",
            "WITH c AS (SELECT 1) DELETE FROM t",
            "SELECT 1; DELETE FROM t",
            "-- comment\nDROP TABLE t"
        );

        assertThat(rejected)
            .allSatisfy(sql -> assertThat(TursoReadOnlySqlPolicy.allows(sql)).isFalse());
    }
}
