package com.investiq.marketdata.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class TursoEquityPublicationStoreTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path temporaryDirectory;

    @Test
    void successfulPublicationUpsertsAreNotRetried() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoEquityPublicationStore store =
            new TursoEquityPublicationStore(turso, mapper);

        store.writeRows("NSE", "publication-1", List.of(publicationRow("hash-1")));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(turso, times(2)).executeScheduledJobStatement(sql.capture(), anyList());
        assertThat(sql.getAllValues().get(0))
            .contains("INSERT INTO investiq_equity_decisions");
        assertThat(sql.getAllValues().get(1))
            .contains("INSERT INTO investiq_equity_summary");
    }

    @Test
    void retriesDecisionUpsertWithIdenticalSqlAndArgsAfterTimeoutFollowingCommit()
        throws Exception {
        try (Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve("publication-write-retry.sqlite")
        )) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
            }
            ScriptUtils.executeSqlScript(
                connection,
                new ClassPathResource("db/turso-migration/V001__investiq_market_data.sql")
            );
            insertInstrument(connection);

            AtomicInteger decisionAttempts = new AtomicInteger();
            HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
            when(turso.executeScheduledJobStatement(anyString(), anyList()))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    List<Object> args = invocation.getArgument(1);
                    ArrayNode result = executeSql(connection, sql, args);
                    if (sql.contains("INSERT INTO investiq_equity_decisions")
                        && decisionAttempts.getAndIncrement() == 0) {
                        throw new IllegalStateException(
                            "Turso scheduled-job statement failed: HTTP_TIMEOUT",
                            new HttpTimeoutException("synthetic timeout after commit")
                        );
                    }
                    return result;
                });
            TursoEquityPublicationStore store =
                new TursoEquityPublicationStore(turso, mapper);

            store.createStagingPublication(
                "NSE", "publication-1", 1, "hash-1", mapper.createObjectNode()
            );
            org.mockito.Mockito.clearInvocations(turso);
            store.writeRows("NSE", "publication-1", List.of(publicationRow("hash-1")));

            ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
            verify(turso, times(3)).executeScheduledJobStatement(sql.capture(), args.capture());

            assertThat(sql.getAllValues().get(0))
                .contains("INSERT INTO investiq_equity_decisions")
                .isEqualTo(sql.getAllValues().get(1));
            assertThat(args.getAllValues().get(0)).isEqualTo(args.getAllValues().get(1));
            assertThat(sql.getAllValues().get(2))
                .contains("INSERT INTO investiq_equity_summary");
            assertThat(countRows(connection, "investiq_equity_decisions")).isEqualTo(1);
            assertThat(countRows(connection, "investiq_equity_summary")).isEqualTo(1);
        }
    }

    @Test
    void repeatedDecisionUpsertTimeoutFailsAfterOneRetry() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenAnswer(invocation -> {
                String sql = invocation.getArgument(0);
                if (sql.contains("INSERT INTO investiq_equity_decisions")) {
                    throw new IllegalStateException(
                        "Turso scheduled-job statement failed: HTTP_TIMEOUT",
                        new HttpTimeoutException("synthetic timeout")
                    );
                }
                return mapper.createArrayNode();
            });
        TursoEquityPublicationStore store =
            new TursoEquityPublicationStore(turso, mapper);

        assertThatThrownBy(() ->
            store.writeRows("NSE", "publication-1", List.of(publicationRow("hash-1")))
        ).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("HTTP_TIMEOUT");

        verify(turso, times(2)).executeScheduledJobStatement(
            contains("INSERT INTO investiq_equity_decisions"),
            anyList()
        );
        verify(turso, never()).executeScheduledJobStatement(
            contains("INSERT INTO investiq_equity_summary"),
            anyList()
        );
    }

    @Test
    void projectsQuoteCheckpointStatusForSourceVersionDiagnostics() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoEquityPublicationStore store =
            new TursoEquityPublicationStore(turso, mapper);

        store.validateActivePublication("ALL_NSE_BSE", "publication-1");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), anyList());
        assertThat(sql.getValue())
            .contains("AS quotes_status")
            .contains("AS quotes_source_version")
            .contains("AS quotes_last_succeeded_at");
    }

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
            JsonNode priorityRows = store.loadPriorityEnrichmentCandidates(
                "NSE", "publication-1", 10
            );
            assertThat(priorityRows).hasSize(1);
            assertThat(priorityRows.get(0).path("last_price_decimal").asText())
                .isEqualTo("100.00");
            assertThat(priorityRows.get(0).path("volume_decimal").asText())
                .isEqualTo("12000");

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
            assertThat(publicationActive(connection, "publication-1")).isFalse();
            assertThat(publicationActive(connection, "publication-2")).isTrue();
            assertThat(activePublicationCount(connection, "NSE")).isEqualTo(1);
            store.rollback("NSE", "publication-1", "equity-publication:NSE", "owner-1");
            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");
            assertThat(publicationActive(connection, "publication-1")).isTrue();
            assertThat(publicationActive(connection, "publication-2")).isFalse();
            assertThat(activePublicationCount(connection, "NSE")).isEqualTo(1);
        }
    }

    private boolean publicationActive(Connection connection, String publicationId)
        throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT is_active FROM investiq_equity_publications "
                + "WHERE publication_id = ?"
        )) {
            statement.setString(1, publicationId);
            var rows = statement.executeQuery();
            return rows.next() && rows.getInt(1) == 1;
        }
    }

    private int activePublicationCount(Connection connection, String universeKey)
        throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT COUNT(*) FROM investiq_equity_publications "
                + "WHERE universe_key = ? AND is_active = 1"
        )) {
            statement.setString(1, universeKey);
            var rows = statement.executeQuery();
            return rows.next() ? rows.getInt(1) : 0;
        }
    }

    @Test
    void activationFlagFailureRestoresPreviousPointerAndActivePublication() throws Exception {
        try (Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve("activation-failure.sqlite")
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

            store.createStagingPublication("NSE", "publication-2", 1, "hash-2",
                mapper.createObjectNode());
            store.writeRows("NSE", "publication-2", List.of(publicationRow("hash-2")));
            assertThat(store.validate("NSE", "publication-2", 1)).isTrue();

            try (Statement statement = connection.createStatement()) {
                statement.execute(
                    "CREATE TRIGGER reject_publication_2_activation "
                        + "BEFORE UPDATE OF is_active ON investiq_equity_publications "
                        + "WHEN NEW.publication_id = 'publication-2' AND NEW.is_active = 1 "
                        + "BEGIN SELECT RAISE(ABORT, 'synthetic activation failure'); END"
                );
            }

            assertThatThrownBy(() -> store.activate(
                "NSE", "publication-2", "equity-publication:NSE", "owner-1"
            ))
                .isInstanceOf(IllegalStateException.class);

            assertThat(store.activeContentHash("NSE")).isEqualTo("hash-1");
            assertThat(publicationActive(connection, "publication-1")).isTrue();
            assertThat(publicationActive(connection, "publication-2")).isFalse();
            assertThat(activePublicationCount(connection, "NSE")).isEqualTo(1);
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT publication_id FROM investiq_equity_publication_pointer "
                    + "WHERE universe_key = ?"
            )) {
                statement.setString(1, "NSE");
                var rows = statement.executeQuery();
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("publication-1");
            }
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
    void boundsInputScanToRequestedPageAndSeparatesSnapshotVersions() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoEquityPublicationStore store =
            new TursoEquityPublicationStore(turso, mapper);

        assertThat(store.loadInputsAfter("", 25, "source-version-1")).isEmpty();
        assertThat(store.loadInputsAfter("", 25, "source-version-1")).isEmpty();
        assertThat(store.loadInputsAfter("", 25, "source-version-2")).isEmpty();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(turso, org.mockito.Mockito.times(2))
            .executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getAllValues())
            .allSatisfy(query -> assertThat(query)
                .contains("q.quote_payload_json AS quote_json")
                .contains("ORDER BY i.instrument_key LIMIT ?"));
        assertThat(args.getAllValues())
            .allSatisfy(parameters -> assertThat(parameters.get(5)).isEqualTo(25));
    }

    @Test
    void persistsAndActivatesFullSyntheticUniverseAcrossWriteBatches() throws Exception {
        int expectedRows = 2827;
        String publicationId = "publication-full-universe";
        String contentHash = "full-universe-hash";
        try (Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve("full-publication.sqlite")
        )) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
            }
            ScriptUtils.executeSqlScript(
                connection,
                new ClassPathResource("db/turso-migration/V001__investiq_market_data.sql")
            );
            insertInstruments(connection, expectedRows);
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

            List<JsonNode> rows = syntheticPublicationRows(expectedRows);
            store.createStagingPublication(
                "NSE",
                publicationId,
                expectedRows,
                contentHash,
                mapper.createObjectNode()
            );
            store.writeRows("NSE", publicationId, rows);

            assertThat(store.validate("NSE", publicationId, expectedRows)).isTrue();
            store.activate("NSE", publicationId, "equity-publication:NSE", "owner-1");

            JsonNode active = store.loadActivePublication("NSE");
            assertThat(active.path("status").asText()).isEqualTo("READY");
            assertThat(active.path("total_symbols").asInt()).isEqualTo(expectedRows);
            assertThat(store.activeContentHash("NSE")).isEqualTo(contentHash);
            assertThat(store.loadPublishedCatalog("NSE", publicationId)).hasSize(expectedRows);
        }
    }

    @Test
    void selectsOnlyActiveCanonicalNseAndUsesCanonicalHistory() throws Exception {
        String canonicalKey = "NSE_EQ|INE0000000001";
        String secondCanonicalKey = "NSE_EQ|INE0000000002";
        String inactiveCanonicalKey = "NSE_EQ|INE0000000003";
        String canonicalBseKey = "BSE_EQ|INE0000000004";
        String legacyPairKey = legacyInstrumentKey(canonicalKey);
        String canonicalHistory = "["
            + "{\"trade_date\":\"2026-01-02\",\"open\":\"12.0\",\"high\":\"13.0\","
            + "\"low\":\"11.0\",\"close\":\"12.5\",\"volume\":\"100\"},"
            + "{\"trade_date\":\"2026-01-03\",\"open\":\"13.0\",\"high\":\"14.0\","
            + "\"low\":\"12.0\",\"close\":\"13.5\",\"volume\":\"200\"}]";
        try (Connection connection = DriverManager.getConnection(
            "jdbc:sqlite:" + temporaryDirectory.resolve("identity-reconciliation.sqlite")
        )) {
            ScriptUtils.executeSqlScript(
                connection,
                new ClassPathResource("db/turso-migration/V001__investiq_market_data.sql")
            );
            insertCatalogInstrument(
                connection,
                canonicalKey,
                "PAIR",
                "UPSTOX",
                "MIC_ISIN",
                "{\"upstox_instrument_key\":\"" + canonicalKey + "\"}",
                "PAIR",
                "INE0000000001"
            );
            insertCatalogInstrument(
                connection,
                secondCanonicalKey,
                "PAIR2",
                "UPSTOX",
                "MIC_ISIN",
                "{\"upstox_instrument_key\":\"" + secondCanonicalKey + "\"}",
                "PAIR2",
                "INE0000000002"
            );
            insertCatalogInstrument(
                connection,
                inactiveCanonicalKey,
                "INACTIVE",
                "UPSTOX",
                "MIC_ISIN",
                "{\"upstox_instrument_key\":\"" + inactiveCanonicalKey + "\"}",
                "INACTIVE",
                "INE0000000003"
            );
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(
                    "UPDATE investiq_instruments SET is_active = 0 "
                        + "WHERE instrument_key = '" + inactiveCanonicalKey + "'"
                );
            }
            insertCatalogInstrument(
                connection,
                legacyPairKey,
                "PAIR",
                "LEGACY_GGHP",
                "LEGACY_PROVIDER_KEY",
                "{\"legacy_gghp\":\"" + canonicalKey + "\"}",
                "PAIR",
                "INE0000000001"
            );
            for (int index = 1; index <= 16; index++) {
                String ticker = String.format(java.util.Locale.ROOT, "SINGLETON%02d", index);
                String singletonCanonicalKey = "NSE_EQ|INE"
                    + String.format(java.util.Locale.ROOT, "%010d", 900000 + index);
                String singletonKey = legacyInstrumentKey(singletonCanonicalKey);
                insertCatalogInstrument(
                    connection,
                    singletonKey,
                    ticker,
                    "LEGACY_GGHP",
                    "LEGACY_PROVIDER_KEY",
                    "{\"legacy_gghp\":\"" + singletonCanonicalKey + "\"}",
                    ticker,
                    "INE" + String.format(java.util.Locale.ROOT, "%010d", 900000 + index)
                );
                insertFundamental(connection, ticker, singletonKey);
            }
            insertBseListing(connection);
            insertCanonicalBse(connection, canonicalBseKey);
            insertHistory(
                connection,
                canonicalKey,
                "UPSTOX",
                canonicalHistory
            );
            insertHistory(
                connection,
                canonicalKey,
                "LEGACY_GGHP_RECONCILED",
                "[{\"trade_date\":\"2026-01-01\",\"close\":\"11.0\"},"
                    + "{\"trade_date\":\"2026-01-02\",\"close\":\"999.0\"}]"
            );

            HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
            when(turso.executeScheduledJobStatement(anyString(), anyList()))
                .thenAnswer(invocation -> executeSql(
                    connection,
                    invocation.getArgument(0),
                    invocation.getArgument(1)
                ));
            TursoEquityPublicationStore store =
                new TursoEquityPublicationStore(turso, mapper);
            int instrumentRowsBefore = countRows(connection, "investiq_instruments");
            int historyRowsBefore = countRows(connection, "investiq_equity_history");

            EquityPublicationStore.InputCoverage coverage = store.loadInputCoverage();
            assertThat(coverage.activeInstrumentCount()).isEqualTo(2);
            assertThat(coverage.verifiedLegacyAliasCount()).isZero();
            assertThat(coverage.expectedUniqueCount()).isEqualTo(2);

            List<JsonNode> firstPage = store.loadInputsAfter("", 1, "synthetic");
            List<JsonNode> secondPage = store.loadInputsAfter(
                firstPage.get(0).path("instrument_key").asText(),
                1,
                "synthetic"
            );
            List<JsonNode> inputs = new ArrayList<>(firstPage);
            inputs.addAll(secondPage);

            assertThat(inputs).hasSize(2);
            assertThat(inputs).extracting(row -> row.path("instrument_key").asText())
                .containsExactly(canonicalKey, secondCanonicalKey)
                .doesNotHaveDuplicates()
                .doesNotContain(
                    legacyPairKey,
                    inactiveCanonicalKey,
                    canonicalBseKey,
                    "BSE_EQ|INE000BSE0001"
                );
            assertThat(inputs.stream()
                .map(row -> row.path("mic").asText() + "|" + row.path("ticker").asText())
                .distinct()
                .toList())
                .hasSize(2);
            assertThat(inputs)
                .allSatisfy(row -> assertThat(row.path("identity_source").asText())
                    .isEqualTo("UPSTOX"));
            JsonNode canonicalInput = inputs.stream()
                .filter(row -> canonicalKey.equals(row.path("instrument_key").asText()))
                .findFirst()
                .orElseThrow();
            assertThat(canonicalInput.path("history_json").asText())
                .isEqualTo(canonicalHistory);
            assertThat(countRows(connection, "investiq_instruments"))
                .isEqualTo(instrumentRowsBefore);
            assertThat(countRows(connection, "investiq_equity_history"))
                .isEqualTo(historyRowsBefore);
        }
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

    private void insertInstruments(Connection connection, int count) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, "
                + "identity_source, provider_ids_json, synced_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
        )) {
            for (int index = 0; index < count; index++) {
                String suffix = String.format(java.util.Locale.ROOT, "%010d", index + 1);
                statement.setString(1, "XNSE|ISIN:INE" + suffix);
                statement.setString(2, "XNSE");
                statement.setString(3, "NSE");
                statement.setString(4, "MIC_ISIN");
                statement.setString(5, String.format(
                    java.util.Locale.ROOT,
                    "SYN%05d",
                    index + 1
                ));
                statement.setString(6, "FIXTURE");
                statement.setString(7, "{}");
                statement.setString(8, "2026-01-01T00:00:00Z");
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertCatalogInstrument(
        Connection connection,
        String instrumentKey,
        String ticker,
        String identitySource,
        String identityScheme,
        String providerIds,
        String tradingSymbol,
        String isin
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, "
                + "trading_symbol, isin, identity_source, provider_ids_json, "
                + "source_payload_json, synced_at"
                + ") VALUES (?, 'XNSE', 'NSE', ?, ?, ?, ?, ?, ?, '{}', ?)"
        )) {
            statement.setString(1, instrumentKey);
            statement.setString(2, identityScheme);
            statement.setString(3, ticker);
            statement.setString(4, tradingSymbol);
            statement.setString(5, isin);
            statement.setString(6, identitySource);
            statement.setString(7, providerIds);
            statement.setString(8, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private void insertBseListing(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, segment, "
                + "instrument_type, trading_symbol, isin, identity_source, "
                + "provider_ids_json, source_payload_json, synced_at"
                + ") VALUES (?, 'XBOM', 'BSE', 'MIC_ISIN', 'BSEONLY', 'BSE_EQ', "
                + "'EQ', 'BSEONLY', 'INE000BSE0001', 'BSE_LISTING', '{}', '{}', ?)"
        )) {
            statement.setString(1, "BSE_EQ|INE000BSE0001");
            statement.setString(2, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private void insertCanonicalBse(Connection connection, String instrumentKey)
        throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, segment, "
                + "instrument_type, trading_symbol, isin, identity_source, "
                + "provider_ids_json, source_payload_json, synced_at"
                + ") VALUES (?, 'XBOM', 'BSE', 'MIC_ISIN', 'BSECANON', 'BSE_EQ', "
                + "'EQ', 'BSECANON', 'INE0000000004', 'UPSTOX', ?, '{}', ?)"
        )) {
            statement.setString(1, instrumentKey);
            statement.setString(
                2,
                "{\"upstox_instrument_key\":\"" + instrumentKey + "\"}"
            );
            statement.setString(3, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private void insertFundamental(
        Connection connection,
        String ticker,
        String instrumentKey
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_equity_fundamentals ("
                + "source, provider_symbol, instrument_key, status, payload_json, synced_at"
                + ") VALUES ('YAHOO_QUERY', ?, ?, 'OK', ?, ?)"
        )) {
            statement.setString(1, ticker + ".NS");
            statement.setString(2, instrumentKey);
            statement.setString(3, "{\"symbol\":\"" + ticker + "\",\"revenue\":1}");
            statement.setString(4, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private void insertHistory(
        Connection connection,
        String instrumentKey,
        String source,
        String candles
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "INSERT INTO investiq_equity_history ("
                + "instrument_key, source, candles_json, bar_count, synced_at"
                + ") VALUES (?, ?, ?, 1, ?)"
        )) {
            statement.setString(1, instrumentKey);
            statement.setString(2, source);
            statement.setString(3, candles);
            statement.setString(4, "2026-01-01T00:00:00Z");
            statement.executeUpdate();
        }
    }

    private String legacyInstrumentKey(String canonicalKey) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
            canonicalKey.getBytes(StandardCharsets.UTF_8)
        );
        return "XNSE|LEGACY_GGHP:" + encoded;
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

    private List<JsonNode> syntheticPublicationRows(int count) {
        List<JsonNode> rows = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            String suffix = String.format(java.util.Locale.ROOT, "%010d", index + 1);
            String instrumentKey = "XNSE|ISIN:INE" + suffix;
            String ticker = String.format(java.util.Locale.ROOT, "SYN%05d", index + 1);
            ObjectNode row = (ObjectNode) publicationRow("full-" + suffix);
            row.put("instrument_key", instrumentKey);
            row.put("ticker", ticker);
            ((ObjectNode) row.path("decision")).put("ticker", ticker);
            rows.add(row);
        }
        return rows;
    }

    private ArrayNode executeSql(
        Connection connection,
        String sql,
        List<Object> args
    ) {
        return EquityPublicationFixture.executeSql(mapper, connection, sql, args);
    }

    private int countRows(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
            var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rows.next();
            return rows.getInt(1);
        }
    }
}
