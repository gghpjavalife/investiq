package com.investiq.equities.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationFixture;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
    properties = {
        "server.address=127.0.0.1",
        "server.port=8082",
        "investiq.equities.read-source=investiq",
        "investiq.market-data.publication.universe-key=NSE_BSE_EQUITIES",
        "investiq.security.allowed-origins[0]=http://127.0.0.1:4300",
        "investiq.research.turso.database-url=",
        "investiq.research.turso.auth-token=",
        "investiq.research.turso.analytics-token=",
        "investiq.scheduling.enabled=false",
        "investiq.scheduling.execution-store=memory",
        "investiq.brokers.vault.enabled=false",
        "investiq.brokers.read-only.enabled=false"
    }
)
@ActiveProfiles("local")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EquityScannerInvestiqHttpIntegrationTests {
    private static final String UNIVERSE_KEY = "NSE_BSE_EQUITIES";
    private static final String PUBLICATION_ID = "http-fixture-publication";
    private static final String LEASE_KEY = "equity-publication:NSE_BSE_EQUITIES";
    private static final String LEASE_OWNER = "http-fixture-owner";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<EquityPublicationFixture.Row> fixtures = fixtureRows(
        Boolean.getBoolean("investiq.test.fixture-server.hold")
    );
    private String checkpointTimestamp;

    @Autowired
    private TestRestTemplate restTemplate;

    @LocalServerPort
    private int port;

    @Autowired
    private EquityPublicationStore publicationStore;

    @MockitoBean
    private HttpTursoResearchRepository turso;

    private Connection fixtureConnection;

    @BeforeEach
    void publishFixture() throws Exception {
        fixtureConnection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (var statement = fixtureConnection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
        }
        ScriptUtils.executeSqlScript(
            fixtureConnection,
            new ClassPathResource("db/turso-migration/V001__investiq_market_data.sql")
        );
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenAnswer(invocation -> EquityPublicationFixture.executeSql(
                mapper,
                fixtureConnection,
                invocation.getArgument(0),
                invocation.getArgument(1)
            ));

        for (EquityPublicationFixture.Row fixture : fixtures) {
            insertInstrument(fixture);
        }
        insertLease();
        insertFreshSourceCheckpoints();

        ObjectNode stats = mapper.createObjectNode();
        stats.put("total_symbols", fixtures.size());
        stats.put("calculation_version", "jev-stage2-v1");
        stats.put("configuration_hash", "fixture-config");
        stats.put("catalog_source_version", checkpointTimestamp);
        ObjectNode sourceVersions = mapper.createObjectNode();
        for (String source : List.of(
            "catalog", "history", "quotes", "fundamentals", "macro"
        )) {
            sourceVersions.put(source, checkpointTimestamp);
        }
        stats.set("source_versions", sourceVersions);

        String marketRegimeHash = EquityPublicationFixture.marketRegimeHash();
        String snapshotVersion = EquityPublicationFixture.snapshotVersion(
            mapper,
            checkpointTimestamp,
            checkpointTimestamp,
            checkpointTimestamp,
            checkpointTimestamp,
            checkpointTimestamp,
            marketRegimeHash
        );
        String contentHash = EquityPublicationFixture.snapshotHash(fixtures, snapshotVersion);
        publicationStore.createStagingPublication(
            UNIVERSE_KEY,
            PUBLICATION_ID,
            fixtures.size(),
            contentHash,
            stats
        );
        publicationStore.writeRows(
            UNIVERSE_KEY,
            PUBLICATION_ID,
            fixtures.stream()
                .<JsonNode>map(row -> EquityPublicationFixture.publicationRow(mapper, row))
                .toList()
        );
        assertThat(publicationStore.validate(
            UNIVERSE_KEY, PUBLICATION_ID, fixtures.size()
        )).isTrue();
        publicationStore.activate(
            UNIVERSE_KEY, PUBLICATION_ID, LEASE_KEY, LEASE_OWNER
        );
    }

    @AfterEach
    void closeFixtureDatabase() throws SQLException {
        if (fixtureConnection != null) {
            fixtureConnection.close();
        }
    }

    @Test
    @Order(1)
    void servesValidatedInvestiqSummariesAndInstrumentDetailsOverHttp() {
        if (Boolean.getBoolean("investiq.test.fixture-server.hold")) {
            return;
        }
        ResponseEntity<JsonNode> sourceResponse = get("/api/v1/equities/scanner/read-source");
        assertThat(sourceResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(sourceResponse.getBody().path("data").path("source").asText())
            .isEqualTo("investiq");

        ResponseEntity<JsonNode> firstPage = get(
            "/api/v1/equities/scanner/summaries"
                + "?universe=all&page=1&size=2&sort=signal&direction=desc"
        );
        assertThat(firstPage.getStatusCode().value())
            .as("Equities response: %s", firstPage.getBody())
            .isEqualTo(200);
        JsonNode firstData = firstPage.getBody().path("data");
        assertThat(firstData.path("total").asInt()).isEqualTo(4);
        assertThat(firstData.path("publicationId").asText()).isEqualTo(PUBLICATION_ID);
        assertThat(firstData.path("rows")).hasSize(2);
        assertThat(firstData.path("rows").get(0).path("ticker").asText()).isEqualTo("ALPHA");
        assertThat(firstData.path("rows").get(0).path("price").asDouble()).isEqualTo(150.0);
        assertThat(firstData.path("rows").get(0).path("dailyChangePct").asDouble())
            .isEqualTo(2.0);
        assertThat(firstData.path("rows").get(0).path("oneMonthChangePct").asDouble())
            .isEqualTo(5.0);
        assertThat(firstData.path("rows").get(0).path("threeMonthChangePct").asDouble())
            .isEqualTo(12.0);
        assertThat(firstData.path("rows").get(0).path("rsi14").asDouble()).isEqualTo(55.0);
        assertThat(firstData.path("rows").get(0).path("piotroskiF").asDouble()).isEqualTo(8.0);

        ResponseEntity<JsonNode> secondPage = get(
            "/api/v1/equities/scanner/summaries"
                + "?universe=all&page=2&size=2&sort=signal&direction=desc"
        );
        assertThat(secondPage.getStatusCode().value()).isEqualTo(200);
        assertThat(secondPage.getBody().path("data").path("total").asInt()).isEqualTo(4);
        assertThat(secondPage.getBody().path("data").path("rows")).hasSize(2);
        assertThat(secondPage.getBody().path("data").path("rows").get(0)
            .path("ticker").asText()).isEqualTo("DELTA");

        ResponseEntity<JsonNode> sorted = get(
            "/api/v1/equities/scanner/summaries"
                + "?universe=all&page=1&size=4&sort=symbol&direction=asc"
        );
        assertThat(sorted.getStatusCode().value()).isEqualTo(200);
        assertThat(tickers(sorted.getBody().path("data").path("rows")))
            .containsExactly("ALPHA", "BETA", "DELTA", "GAMMA");

        String filters = URLEncoder.encode(
            "{\"quickFilter\":\"passed\",\"columns\":{}}",
            StandardCharsets.UTF_8
        );
        ResponseEntity<JsonNode> filtered = get(
            "/api/v1/equities/scanner/summaries?universe=nse&page=1&size=10"
                + "&sort=symbol&direction=asc&filters=" + filters
        );
        assertThat(filtered.getStatusCode().value()).isEqualTo(200);
        assertThat(filtered.getBody().path("data").path("total").asInt()).isEqualTo(2);
        assertThat(tickers(filtered.getBody().path("data").path("rows")))
            .containsExactly("ALPHA", "BETA");

        ResponseEntity<JsonNode> bse = get(
            "/api/v1/equities/scanner/summaries"
                + "?universe=bse&page=1&size=10&sort=symbol&direction=asc"
        );
        assertThat(bse.getStatusCode().value()).isEqualTo(200);
        assertThat(bse.getBody().path("data").path("total").asInt()).isEqualTo(1);
        assertThat(tickers(bse.getBody().path("data").path("rows")))
            .containsExactly("DELTA");

        String noMatches = URLEncoder.encode(
            "{\"quickFilter\":\"compounders\",\"columns\":{}}",
            StandardCharsets.UTF_8
        );
        ResponseEntity<JsonNode> empty = get(
            "/api/v1/equities/scanner/summaries?universe=all&page=1&size=10"
                + "&sort=signal&direction=desc&filters=" + noMatches
        );
        assertThat(empty.getStatusCode().value()).isEqualTo(200);
        assertThat(empty.getBody().path("data").path("total").asInt()).isZero();
        assertThat(empty.getBody().path("data").path("rows")).isEmpty();

        String instrumentKey = URLEncoder.encode(
            fixtures.get(0).instrumentKey(),
            StandardCharsets.UTF_8
        );
        ResponseEntity<JsonNode> details = get(
            "/api/v1/equities/scanner/details/" + instrumentKey
        );
        assertThat(details.getStatusCode().value()).isEqualTo(200);
        assertThat(details.getBody().path("data").path("row").path("ticker").asText())
            .isEqualTo("ALPHA");
        assertThat(details.getBody().path("data").path("row").path("historyBars").asInt())
            .isEqualTo(220);

        String missingKey = URLEncoder.encode(
            "XNSE|ISIN:INE999MISS9999",
            StandardCharsets.UTF_8
        );
        ResponseEntity<JsonNode> missing = get(
            "/api/v1/equities/scanner/details/" + missingKey
        );
        assertThat(missing.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    @Order(2)
    void holdsIsolatedFixtureServerForManualBrowserVerification() throws Exception {
        if (!Boolean.getBoolean("investiq.test.fixture-server.hold")) {
            return;
        }
        Path stopSignal = Path.of(System.getProperty(
            "investiq.test.fixture-server.stop-file",
            "target/equity-fixture.stop"
        ));
        while (!Files.exists(stopSignal)) {
            Thread.sleep(250);
        }
    }

    private ResponseEntity<JsonNode> get(String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin("http://127.0.0.1:4300");
        return restTemplate.exchange(
            URI.create("http://127.0.0.1:" + port + path),
            HttpMethod.GET,
            new HttpEntity<>(headers),
            JsonNode.class
        );
    }

    private List<String> tickers(JsonNode rows) {
        return StreamSupport.stream(rows.spliterator(), false)
            .map(row -> row.path("ticker").asText())
            .toList();
    }

    private void insertInstrument(EquityPublicationFixture.Row fixture) throws SQLException {
        try (PreparedStatement statement = fixtureConnection.prepareStatement(
            "INSERT INTO investiq_instruments ("
                + "instrument_key, mic, exchange, identity_scheme, ticker, identity_source, "
                + "provider_ids_json, synced_at, display_name, segment, instrument_type, "
                + "source_payload_json, content_hash, source_updated_at"
                + ") VALUES (?, ?, ?, 'MIC_ISIN', ?, 'FIXTURE', '{}', ?, ?, "
                + "'EQ', 'EQUITY', '{}', ?, '2026-01-01T00:00:00Z')"
        )) {
            statement.setString(1, fixture.instrumentKey());
            statement.setString(2, fixture.mic());
            statement.setString(3, fixture.exchange());
            statement.setString(4, fixture.ticker());
            statement.setString(5, Instant.now().toString());
            statement.setString(6, fixture.ticker() + " Corporation");
            statement.setString(7, "instrument-" + fixture.hash());
            statement.executeUpdate();
        }
    }

    private void insertLease() throws SQLException {
        try (PreparedStatement statement = fixtureConnection.prepareStatement(
            "INSERT INTO investiq_job_leases "
                + "(lease_key, owner, expires_at, updated_at) VALUES (?, ?, ?, ?)"
        )) {
            statement.setString(1, LEASE_KEY);
            statement.setString(2, LEASE_OWNER);
            statement.setString(3, "2099-01-01T00:00:00.000000000Z");
            statement.setString(4, Instant.now().toString());
            statement.executeUpdate();
        }
    }

    private void insertFreshSourceCheckpoints() throws SQLException {
        checkpointTimestamp = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        String[][] checkpoints = {
            {"UPSTOX+BSE", "INSTRUMENT_CATALOG"},
            {"UPSTOX", "EQUITY_HISTORY"},
            {"UPSTOX", "EQUITY_QUOTES"},
            {"YAHOO_QUERY", "EQUITY_FUNDAMENTALS"},
            {"YAHOO_FINANCE", "MACRO_CONTEXT"}
        };
        try (PreparedStatement statement = fixtureConnection.prepareStatement(
            "INSERT INTO investiq_source_sync_state "
                + "(source, dataset, status, checkpoint_json, source_version, "
                + "last_attempted_at, last_succeeded_at, updated_at) "
                + "VALUES (?, ?, 'SUCCEEDED', '{}', ?, ?, ?, ?)"
        )) {
            for (String[] checkpoint : checkpoints) {
                statement.setString(1, checkpoint[0]);
                statement.setString(2, checkpoint[1]);
                statement.setString(3, checkpointTimestamp);
                statement.setString(4, checkpointTimestamp);
                statement.setString(5, checkpointTimestamp);
                statement.setString(6, checkpointTimestamp);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static List<EquityPublicationFixture.Row> fixtureRows(boolean includePaginationRows) {
        List<EquityPublicationFixture.Row> rows = new java.util.ArrayList<>(List.of(
            new EquityPublicationFixture.Row(
                "XNSE|ISIN:INE000ALP0001", "ALPHA", "NSE", "XNSE", "alpha",
                95, "STRONG BUY", "SHORT + LONG", true,
                "150.00", "2.00", "5.00", "12.00", 8, 55.0, 2.0, 18
            ),
            new EquityPublicationFixture.Row(
                "XNSE|ISIN:INE000BET0001", "BETA", "NSE", "XNSE", "beta",
                75, "BUY", "SHORT", true,
                "100.00", "1.25", "4.50", "8.50", 7, 60.0, 1.2, 14
            ),
            new EquityPublicationFixture.Row(
                "XNSE|ISIN:INE000GAM0001", "GAMMA", "NSE", "XNSE", "gamma",
                20, "REJECTED", "REJECT", false,
                "50.00", "-1.00", "-2.00", "-5.00", 2, 35.0, 0.8, 3
            ),
            new EquityPublicationFixture.Row(
                "XBOM|ISIN:INE000DEL0001", "DELTA", "BSE", "XBOM", "delta",
                68, "BUY", "SHORT", true,
                "80.00", "0.75", "2.00", "6.00", 6, 48.0, 1.6, 12
            )
        ));
        if (includePaginationRows) {
            for (int index = 1; index <= 8; index++) {
                String number = String.format("%04d", index);
                rows.add(new EquityPublicationFixture.Row(
                    "XNSE|ISIN:INE000EXT" + number,
                    "EXTRA" + number,
                    "NSE",
                    "XNSE",
                    "extra-" + number,
                    70 - index,
                    "BUY",
                    "SHORT",
                    true,
                    "60.00",
                    "0.50",
                    "1.00",
                    "3.00",
                    6,
                    50.0,
                    1.1,
                    11
                ));
            }
        }
        return List.copyOf(rows);
    }
}
