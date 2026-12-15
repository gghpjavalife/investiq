package com.investiq.portfolio.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.service.TursoResearchProperties;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class HttpTursoResearchRepositoryTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void appliesGGHPJevSignalMappingAndPrecedence() {
        assertThat(HttpTursoResearchRepository.classifyJevSignal(
            14, 0.94, "3–12M • 3Y+", true
        )).isEqualTo("BUY");
        assertThat(HttpTursoResearchRepository.classifyJevSignal(
            15, 0.94, "3–12M • 3Y+", true
        )).isEqualTo("STRONG BUY");
        assertThat(HttpTursoResearchRepository.classifyJevSignal(
            13, 0.42, "3–12M", false
        )).isEqualTo("REJECTED");
        assertThat(HttpTursoResearchRepository.classifyJevSignal(
            6, 0.46, "3–12M • 3Y+", false
        )).isEqualTo("REJECTED");
    }

    @Test
    void verifiesBseAgainstPreviouslyVerifiedTursoBatchWhenAuthorizedTursoIsPresent() {
        String databaseUrl = System.getenv("TURSO_PRIMARY_DB_URL");
        String authToken = System.getenv("TURSO_AUTH_TOKEN");
        Assumptions.assumeTrue(
            databaseUrl != null && !databaseUrl.isBlank()
                && authToken != null && !authToken.isBlank(),
            "Read-only Turso credentials are not available in this test process."
        );
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                databaseUrl,
                authToken,
                System.getenv("UPSTOX_ANALYTICS_TOKEN"),
                100
            ),
            mapper
        );
        var result = repository.findForResearchIdentities(
            List.of(new HoldingResearchIdentity("BSE", "NSE", null))
        );

        assertThat(result).containsOnlyKeys("BSE");
        assertThat(result.get("BSE").action()).isEqualTo("BUY");
        assertThat(result.get("BSE").researchBatchId()).isEqualTo("20261211_153211_997231");
        assertThat(result.get("BSE").horizon()).isNotBlank();
        assertThat(result.get("BSE").positiveChecks()).isNotNull();
        assertThat(result.get("BSE").gateReason()).isNotBlank();
        assertThat(result.get("BSE").researchPublishedAt()).isNotBlank();
        assertThat(result.get("BSE").researchUpdatedAt()).isNotBlank();
    }

    @Test
    void reportsMissingConfigurationWithoutExposingValues(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(null, null, 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")))
            .extractingByKey("ABC")
            .extracting(enrichment -> enrichment.researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=MISSING_CONFIGURATION")
            .contains("queryId=active-batch")
            .contains("errorCode=DATABASE_URL_AND_AUTH_TOKEN_MISSING");
    }

    @Test
    void classifiesNetworkFailureWithoutExposingValues(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new java.net.ConnectException("provider unavailable"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "https://example.turso.io",
                "test-only-token",
                100
            ),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")))
            .extractingByKey("ABC")
            .extracting(enrichment -> enrichment.researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=NETWORK_FAILURE")
            .contains("queryId=active-batch")
            .contains("errorCode=CONNECTION_FAILED")
            .doesNotContain("test-only-token");
    }

    @Test
    void classifiesAuthenticationHttpFailure(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(401);
        when(response.body()).thenReturn("private provider response");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")).get("ABC").researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=AUTHENTICATION_FAILURE")
            .contains("httpStatus=401")
            .contains("queryId=active-batch")
            .contains("errorCode=HTTP_401")
            .doesNotContain("test-only-token", "private provider response");
    }

    @Test
    void classifiesNonAuthenticationHttpProviderFailure(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(503);
        when(response.body()).thenReturn("private provider response");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")).get("ABC").researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=HTTP_PROVIDER_FAILURE")
            .contains("httpStatus=503")
            .contains("queryId=active-batch")
            .contains("errorCode=HTTP_503")
            .doesNotContain("test-only-token", "private provider response");
    }

    @Test
    void classifiesSqlSchemaFailureFromHranaErrorCode(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
            {"results":[{"type":"error","error":{
              "code":"SQLITE_ERROR","message":"no such table: private_table"
            }}]}
            """);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")).get("ABC").researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=SQL_SCHEMA_MISMATCH")
            .contains("httpStatus=200")
            .contains("queryId=active-batch")
            .contains("errorCode=SQLITE_ERROR")
            .doesNotContain("private_table", "test-only-token");
    }

    @Test
    void classifiesHttpTimeout(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new HttpTimeoutException("timed out"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC")).get("ABC").researchStatus())
            .isEqualTo("LOOKUP_FAILED");
        assertThat(output.getOut() + output.getErr())
            .contains("category=NETWORK_TIMEOUT")
            .contains("queryId=active-batch")
            .contains("errorCode=HTTP_TIMEOUT");
    }

    @Test
    void classifiesSuccessfulEmptyFeatureQueryAsNoRecord(CapturedOutput output) throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metaResponse = mock(HttpResponse.class);
        when(metaResponse.statusCode()).thenReturn(200);
        when(metaResponse.body()).thenReturn("""
            {"results":[{"type":"ok","response":{"result":{
              "cols":[{"name":"active_batch_id"},{"name":"published_at_ist"}],
              "rows":[[{"type":"text","value":"batch-test"},{"type":"text","value":"2026-12-14"}]]
            }}}]}
            """);
        HttpResponse<String> featureResponse = mock(HttpResponse.class);
        when(featureResponse.statusCode()).thenReturn(200);
        when(featureResponse.body()).thenReturn("""
            {"results":[{"type":"ok","response":{"result":{
              "cols":[{"name":"ticker"}],"rows":[]
            }}}]}
            """);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metaResponse, featureResponse);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC"))).isEmpty();
        assertThat(output.getOut() + output.getErr())
            .contains("category=RESEARCH_RECORD_MISSING")
            .contains("queryId=scanner-features")
            .contains("errorCode=NO_MATCHING_RECORDS");
    }

    @SuppressWarnings("unchecked")
    @Test
    void retrievesAndNormalizesVerifiedScannerFields() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metaResponse = mock(HttpResponse.class);
        when(metaResponse.statusCode()).thenReturn(200);
        when(metaResponse.body()).thenReturn("""
            {"results":[{"type":"ok","response":{"result":{
              "cols":[{"name":"active_batch_id"}],
              "rows":[[{"type":"text","value":"batch-20261213"}]]
            }}}]}
            """);
        HttpResponse<String> rowResponse = mock(HttpResponse.class);
        when(rowResponse.statusCode()).thenReturn(200);
        when(rowResponse.body()).thenReturn("""
            {"results":[{"type":"ok","response":{"result":{
              "cols":[
                {"name":"instrument_key"},{"name":"ticker"},{"name":"exchange"},
                {"name":"is_fno"},{"name":"positive_checks"},{"name":"horizon_tag"},
                {"name":"change_pct"},{"name":"return_1m_pct"},{"name":"return_3m_pct"},
                {"name":"row_payload_json"}
              ],
              "rows":[[
                {"type":"text","value":"NSE_EQ|ABC"},{"type":"text","value":"ABC"},
                {"type":"text","value":"NSE"},{"type":"integer","value":"1"},
                {"type":"integer","value":"15"},{"type":"text","value":"SHORT + LONG"},
                {"type":"float","value":1.25},{"type":"float","value":2.5},
                {"type":"float","value":7.5},{"type":"text","value":"{\\"decision\\":{\\"passed\\":true,\\"signal_tier\\":\\"STRONG_BUY\\"},\\"features\\":{}}"}
              ]]
            }}}]}
            """);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metaResponse, rowResponse);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "libsql://example.turso.io",
                "test-only-token",
                100
            ),
            mapper,
            client
        );

        var result = repository.findForHoldings(List.of("ABC"));

        assertThat(result).containsKey("ABC");
        var enrichment = result.get("ABC");
        assertThat(enrichment.action()).isEqualTo("ADD / STRONG BUY");
        assertThat(enrichment.horizon()).isEqualTo("3–12M • 3Y+");
        assertThat(enrichment.positiveChecks()).isEqualTo(15);
        assertThat(enrichment.oneMonthChangePercentage()).isEqualByComparingTo("2.50000000");
        assertThat(enrichment.fno()).isTrue();
    }

    @SuppressWarnings("unchecked")
    @Test
    void loadsPublishedCatalogAndSelectedRowsFromTheActiveBatch() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metadata = httpResponse(tursoResult(
            List.of("active_batch_id", "published_at_ist", "total_symbols", "stats_json"),
            List.of(List.of("batch-20261214", "2026-12-14T09:00:00+05:30", 1,
                "{\"symbols\":1,\"stage2_passed\":1}"))
        ));
        HttpResponse<String> catalog = httpResponse(tursoResult(
            List.of("instrument_key", "ticker", "exchange", "sector", "is_fno"),
            List.of(List.of("NSE_EQ|ABC", "ABC", "NSE", "Industrials", 1))
        ));
        var payloadNode = mapper.createObjectNode();
        payloadNode.set(
            "instrument",
            mapper.valueToTree(Map.of("instrument_key", "NSE_EQ|ABC", "symbol", "ABC"))
        );
        payloadNode.set(
            "quote",
            mapper.valueToTree(Map.of(
                "instrument_key", "NSE_EQ|ABC",
                "last_price", 100.0,
                "timestamp", "2026-12-14T09:00:00+05:30",
                "is_circuit_locked", false
            ))
        );
        var featureNode = payloadNode.putObject("features");
        featureNode.put("rvol_20", 1.2);
        featureNode.put("rsi_14", 56.0);
        featureNode.put("sma_50", 90.0);
        featureNode.put("return_1d_pct", 1.25);
        featureNode.put("return_1m_pct", 2.5);
        featureNode.put("return_3m_pct", 7.5);
        payloadNode.set(
            "decision",
            mapper.valueToTree(Map.of(
                "passed", true,
                "score", 15,
                "gate_why_reason", "All Gates Passed"
            ))
        );
        payloadNode.set(
            "fundamentals",
            mapper.valueToTree(Map.of("piotroski_f_score", 7, "altman_z_score", 3.2))
        );
        payloadNode.set("macro", mapper.valueToTree(Map.of("^NSEI", Map.of("close", 24_000.0))));
        payloadNode.put("macro_fetched_at", "2026-12-14T08:55:00+05:30");
        String payload = mapper.writeValueAsString(payloadNode);
        HttpResponse<String> rowResponse = httpResponse(tursoResult(
            List.of(
                "instrument_key", "ticker", "exchange", "sector", "is_fno", "ltp",
                "change_pct", "spread_pct", "volume", "turnover_20d", "adx_14",
                "choppiness_14", "piotroski_f", "altman_z", "promoter_pledge_pct",
                "positive_checks", "horizon_tag", "return_1d_pct", "return_1m_pct",
                "return_3m_pct", "is_locked", "row_payload_json", "updated_at"
            ),
            List.of(java.util.Arrays.asList(
                "NSE_EQ|ABC", "ABC", "NSE", "Industrials", 1, 100.0, null, 0.1,
                100_000.0, 80_000.0, 25.0, 50.0, 7.0, 3.2, 4.0, 15,
                "SHORT + LONG", null, null, null, 0, payload, "2026-12-14T09:00:00+05:30"
            ))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metadata, catalog, metadata, rowResponse);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        var publishedCatalog = repository.findPublishedEquityScannerCatalog();
        var publishedRows = repository.findPublishedEquityScannerRows(
            List.of("nse_eq:abc")
        );

        assertThat(publishedCatalog.status()).isEqualTo("AVAILABLE");
        assertThat(publishedCatalog.totalSymbols()).isEqualTo(1);
        assertThat(publishedCatalog.listings()).containsExactly(
            new com.investiq.portfolio.model.PublishedEquityScannerListing(
                "ABC", "NSE_EQ|ABC", "NSE", "Industrials", true
            )
        );
        assertThat(publishedRows.status()).isEqualTo("AVAILABLE");
        assertThat(publishedRows.rows()).hasSize(1);
        assertThat(publishedRows.rows().getFirst().recommendation()).isEqualTo("STRONG BUY");
        assertThat(publishedRows.rows().getFirst().stage2Passed()).isTrue();
        assertThat(publishedRows.rows().getFirst().relativeVolume()).isEqualTo(1.2);
        assertThat(publishedRows.rows().getFirst().piotroskiF()).isEqualTo(7.0);
        assertThat(publishedRows.rows().getFirst().gateReason()).isEqualTo("All Gates Passed");
        assertThat(publishedRows.rows().getFirst().dailyChangePct()).isEqualTo(1.25);
        assertThat(publishedRows.rows().getFirst().oneMonthChangePct()).isEqualTo(2.5);
        assertThat(publishedRows.rows().getFirst().threeMonthChangePct()).isEqualTo(7.5);
        assertThat(publishedRows.rows().getFirst().macroFetchedAt())
            .isEqualTo("2026-12-14T08:55:00+05:30");
    }

    @Test
    void reportsUnavailableCatalogWhenTursoIsNotConfigured() {
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(null, null, 100),
            mapper,
            mock(HttpClient.class)
        );

        assertThat(repository.findPublishedEquityScannerCatalog().status())
            .isEqualTo("UNAVAILABLE");
    }

    @Test
    void readsAndUpsertsPublishedEquityThesisCacheEntries() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> cached = httpResponse(tursoResult(
            List.of("thesis_json", "created_at"),
            List.of(List.of("{\"symbol\":\"ABC\",\"stance\":\"HOLD\"}", 1_765_700_000L))
        ));
        HttpResponse<String> upserted = httpResponse(tursoResult(List.of(), List.of()));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(cached, upserted);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        var result = repository.findCachedEquityThesis("NSE_EQ|ABC:cache-digest");
        boolean saved = repository.saveCachedEquityThesis(
            "NSE_EQ|ABC:cache-digest",
            "NSE_EQ|ABC",
            "{\"symbol\":\"ABC\",\"stance\":\"HOLD\"}",
            1_765_700_000L
        );

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().thesis().path("symbol").textValue()).isEqualTo("ABC");
        assertThat(result.orElseThrow().createdAtEpochSeconds()).isEqualTo(1_765_700_000L);
        assertThat(saved).isTrue();
    }

    private HttpResponse<String> httpResponse(String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body);
        return response;
    }

    private String tursoResult(List<String> columns, List<List<Object>> rows)
        throws Exception {
        List<Map<String, Object>> encodedColumns = columns.stream()
            .map(name -> Map.<String, Object>of("name", name))
            .toList();
        List<List<Map<String, Object>>> encodedRows = new ArrayList<>();
        for (List<Object> row : rows) {
            encodedRows.add(row.stream().map(this::tursoCell).toList());
        }
        Map<String, Object> result = Map.of(
            "cols", encodedColumns,
            "rows", encodedRows
        );
        return mapper.writeValueAsString(Map.of(
            "results",
            List.of(Map.of("type", "ok", "response", Map.of("result", result)))
        ));
    }

    private Map<String, Object> tursoCell(Object value) {
        Map<String, Object> cell = new LinkedHashMap<>();
        if (value == null) {
            cell.put("type", "null");
        } else if (value instanceof Integer || value instanceof Long) {
            cell.put("type", "integer");
            cell.put("value", value.toString());
        } else if (value instanceof Number) {
            cell.put("type", "float");
            cell.put("value", value);
        } else {
            cell.put("type", "text");
            cell.put("value", value.toString());
        }
        return cell;
    }
}
