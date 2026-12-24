package com.investiq.marketdata.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class TursoEquityPublicationStoreTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path temporaryDirectory;

    @Test
    void stagesActivatesAndRollsBackPublicationUsingIsolatedSqlite() throws Exception {
        try (Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve("publication.sqlite")
        )) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
            }
            ScriptUtils.executeSqlScript(
                connection,
                new ClassPathResource("db/turso-migration/V001__investiq_market_data.sql")
            );
            insertInstrument(connection);
            insertPublicationLease(connection);

            HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
            when(turso.executeScheduledJobStatement(anyString(), anyList()))
                .thenAnswer(invocation -> executeSql(
                    connection,
                    invocation.getArgument(0),
                    invocation.getArgument(1)
                ));
            TursoEquityPublicationStore store =
                new TursoEquityPublicationStore(turso, mapper);

            store.createStagingPublication("NSE", "publication-1", 1, "hash-1",
                mapper.createObjectNode());
            store.writeRows("NSE", "publication-1", List.of(publicationRow("hash-1")));
            assertThat(store.validate("NSE", "publication-1", 1)).isTrue();
            store.activate("NSE", "publication-1", "equity-publication:NSE", "owner-1");
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");

            JsonNode firstPage = store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc",
                mapper.createObjectNode()
            );
            assertThat(firstPage.path("total").asInt()).isEqualTo(1);
            assertThat(firstPage.path("rows")).hasSize(1);
            assertThat(firstPage.path("rows").get(0).path("instrument_key").asText())
                .isEqualTo("XNSE|ISIN:INE000SYN0001");
            JsonNode candidates = store.loadSummaryCandidates(
                "NSE", "publication-1", "all", "symbol", "asc",
                mapper.createObjectNode()
            );
            assertThat(candidates).hasSize(1);
            assertThat(store.loadLegacySpreadGateInputs("NSE", "publication-1"))
                .isEmpty();
            JsonNode fundamentalSortedPage = store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "fund_grade", "desc",
                mapper.createObjectNode()
            );
            assertThat(fundamentalSortedPage.path("rows")).hasSize(1);
            ObjectNode passedFilter = mapper.createObjectNode();
            passedFilter.put("quickFilter", "passed");
            assertThat(store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc", passedFilter
            ).path("total").asInt()).isEqualTo(1);

            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE investiq_equity_summary SET "
                        + "score = NULL, verdict = NULL, stage2_passed = NULL, "
                        + "horizon = '3–12M', change_pct_decimal = '0', "
                        + "return_1d_pct_decimal = '-0.2', indicators_json = '{}' "
                        + "WHERE publication_id = 'publication-1'"
                );
                statement.executeUpdate(
                    "UPDATE investiq_equity_decisions SET row_payload_json = "
                        + "'{\"decision\":{\"score\":91,\"signal_tier\":\"STRONG_BUY\","
                        + "\"passed\":true},\"features\":{\"rsi_14\":61.2,\"rvol_20\":1.8}}' "
                        + "WHERE publication_id = 'publication-1'"
                );
            }
            JsonNode migratedPage = store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc",
                mapper.createObjectNode()
            ).path("rows").get(0);
            assertThat(migratedPage.path("score").asInt()).isEqualTo(91);
            assertThat(migratedPage.path("verdict").asText()).isEqualTo("STRONG_BUY");
            assertThat(migratedPage.path("stage2_passed").asInt()).isEqualTo(1);
            assertThat(migratedPage.path("source_rsi_14").asDouble()).isEqualTo(61.2);
            assertThat(migratedPage.path("source_rvol_20").asDouble()).isEqualTo(1.8);

            ObjectNode readyAiFilter = mapper.createObjectNode().put("quickFilter", "ready-ai");
            assertThat(store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc", readyAiFilter
            ).path("total").asInt()).isEqualTo(1);
            ObjectNode volumeFilter = mapper.createObjectNode().put("quickFilter", "volume");
            assertThat(store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc", volumeFilter
            ).path("total").asInt()).isEqualTo(1);
            ObjectNode horizonFilter = mapper.createObjectNode();
            ObjectNode horizonColumns = horizonFilter.putObject("columns");
            horizonColumns.putObject("investment_tag").put("selected", "3–12M");
            assertThat(store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 0, "signal", "desc", horizonFilter
            ).path("total").asInt()).isEqualTo(1);

            JsonNode emptyPage = store.loadSummaryPage(
                "NSE", "publication-1", "all", 10, 10, "signal", "desc",
                mapper.createObjectNode()
            );
            assertThat(emptyPage.path("total").asInt()).isEqualTo(1);
            assertThat(emptyPage.path("rows")).isEmpty();
            assertThat(store.loadPublishedCatalog("NSE", "publication-1")).hasSize(1);
            assertThat(store.loadSummaryDetails(
                "NSE", "publication-1", "XNSE|ISIN:INE000SYN0001"
            ).path("instrument_key").asText()).isEqualTo("XNSE|ISIN:INE000SYN0001");

            store.createStagingPublication("NSE", "publication-2", 1, "hash-2",
                mapper.createObjectNode());
            assertThat(store.validate("NSE", "publication-2", 1)).isFalse();
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");

            store.writeRows("NSE", "publication-2", List.of(publicationRow("hash-2")));
            assertThat(store.validate("NSE", "publication-2", 1)).isTrue();
            assertThatThrownBy(() -> store.activate(
                "NSE", "publication-2", "equity-publication:NSE", "wrong-owner"
            )).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("active equity publication pointer");
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");
            store.activate("NSE", "publication-2", "equity-publication:NSE", "owner-1");
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-2");
            store.rollback("NSE", "publication-1", "equity-publication:NSE", "owner-1");
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");
        }
    }

    @Test
    void loadsOneStoredNiftyMarketRegimeSnapshot() throws Exception {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(mapper.createObjectNode()
                .put("payload_json", "{\"close\":120.5,\"dma_200\":110.25}")));

        JsonNode regime = new TursoEquityPublicationStore(turso, mapper).loadMarketRegime();

        assertThat(regime.path("close").asDouble()).isEqualTo(120.5);
        assertThat(regime.path("dma_200").asDouble()).isEqualTo(110.25);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("FROM investiq_market_context")
            .contains("context_key = '^NSEI' LIMIT 1");
        assertThat(args.getValue()).isEmpty();
    }

    @Test
    void resumesMatchingStagingPublicationAfterInsertConflict() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode())
            .thenReturn(mapper.createArrayNode().add(mapper.createObjectNode()
                .put("status", "STAGING")
                .put("total_symbols", 1)
                .put("content_hash", "snapshot-hash")));

        new TursoEquityPublicationStore(turso, mapper).createStagingPublication(
            "NSE_BSE_EQUITIES",
            "jev-stage2-v1-snapshot-hash",
            1,
            "snapshot-hash",
            mapper.createObjectNode()
        );
    }

    @Test
    void rejectsStagingPublicationWithDifferentSnapshot() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode())
            .thenReturn(mapper.createArrayNode().add(mapper.createObjectNode()
                .put("status", "STAGING")
                .put("total_symbols", 1)
                .put("content_hash", "different-hash")));

        assertThatThrownBy(() -> new TursoEquityPublicationStore(turso, mapper)
            .createStagingPublication(
                "NSE_BSE_EQUITIES",
                "jev-stage2-v1-snapshot-hash",
                1,
                "snapshot-hash",
                mapper.createObjectNode()
            ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("valid staged equity publication");
    }

    private void insertInstrument(Connection connection) throws SQLException {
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
            statement.setString(6, "FIXTURE");
            statement.setString(7, "{}");
            statement.setString(8, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private void insertPublicationLease(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_job_leases "
                + "(lease_key, owner, expires_at, updated_at) VALUES (?, ?, ?, ?)"
        )) {
            statement.setString(1, "equity-publication:NSE");
            statement.setString(2, "owner-1");
            statement.setString(3, "2099-01-01T00:00:00.000000000Z");
            statement.setString(4, "2026-01-01T00:00:00.000000000Z");
            statement.executeUpdate();
        }
    }

    private JsonNode publicationRow(String hash) {
        return EquityPublicationFixture.publicationRow(
            mapper,
            EquityPublicationFixture.standardRow(hash)
        );
    }

    private ArrayNode executeSql(
        Connection connection,
        String sql,
        List<Object> args
    ) {
        return EquityPublicationFixture.executeSql(mapper, connection, sql, args);
    }
}
