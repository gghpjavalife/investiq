package com.investiq.portfolio.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.equities.service.JevEligibilityPolicy;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.service.TursoResearchProperties;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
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
    void appliesPythonHomeGateReasonPrecedence() {
        assertThat(HttpTursoResearchRepository.portfolioGateReason(
            "ADD / STRONG BUY",
            "3–12M • 3Y+",
            "All Gates Passed",
            0.94,
            15,
            7
        )).isEqualTo("Tech 15/22 • Low Rel Vol");
        assertThat(HttpTursoResearchRepository.portfolioGateReason(
            "TRIM / EXIT",
            "REJECT",
            "ADX < 18",
            1.2,
            15,
            7
        )).isEqualTo("Horizon REJECT");
        assertThat(HttpTursoResearchRepository.portfolioGateReason(
            "TRIM / EXIT",
            "3Y+",
            "ADX < 18",
            1.2,
            5,
            7
        )).isEqualTo("ADX < 18");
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
    void retriesOneFailedReadAfterPartialHttpResponse() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> recovered = httpResponse(tursoResult(
            List.of("probe"),
            List.of(List.of("ok"))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new java.io.IOException(
                "partial response",
                new java.io.EOFException("response ended before headers")
            ))
            .thenReturn(recovered);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        JsonNode rows = repository.executeScheduledJobStatement(
            "SELECT 'ok' AS probe",
            List.of()
        );

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("probe").asText()).isEqualTo("ok");
        verify(client, times(2)).send(
            any(HttpRequest.class),
            any(HttpResponse.BodyHandler.class)
        );
    }

    @Test
    void stopsAfterOneRetryWhenReadTransportKeepsFailing() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new java.io.IOException("premature EOF"))
            .thenThrow(new java.io.IOException("premature EOF"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThatThrownBy(() -> repository.executeScheduledJobStatement(
            "SELECT 1 AS probe",
            List.of()
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NETWORK_IO_ERROR");
        verify(client, times(2)).send(
            any(HttpRequest.class),
            any(HttpResponse.BodyHandler.class)
        );
    }

    @Test
    void doesNotRetryStatementThatCouldModifyDataAfterIoFailure() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new java.io.IOException("connection closed"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThatThrownBy(() -> repository.executeScheduledJobStatement(
            "UPDATE investiq_equity_prices SET quote_timestamp = ?",
            List.of("not-executed")
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NETWORK_IO_ERROR");
        verify(client, times(1)).send(
            any(HttpRequest.class),
            any(HttpResponse.BodyHandler.class)
        );
    }

    @Test
    void doesNotRetryArbitraryMutatingStatementAfterHttpTimeout() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new HttpTimeoutException("timed out"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        assertThatThrownBy(() -> repository.executeScheduledJobStatement(
            "UPDATE investiq_equity_prices SET quote_timestamp = ?",
            List.of("not-executed")
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("HTTP_TIMEOUT");

        verify(client, times(1)).send(
            any(HttpRequest.class),
            any(HttpResponse.BodyHandler.class)
        );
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
                {"type":"float","value":0.0},{"type":"float","value":0.0},
                {"type":"float","value":0.0},{"type":"text","value":"{\\"decision\\":{\\"passed\\":true,\\"signal_tier\\":\\"STRONG_BUY\\",\\"gate_why_reason\\":\\"All Gates Passed\\"},\\"features\\":{\\"last_price\\":100.0,\\"atr_14\\":2.5,\\"sma_20\\":90.0,\\"rvol_20\\":0.94,\\"return_1d_pct\\":1.25,\\"return_1m_pct\\":2.5,\\"return_3m_pct\\":7.5},\\"fundamentals\\":{\\"values\\":{\\"roe\\":15.5}}}"}
              ]]
            }}}]}
            """);
        String analyticsToken = "test-analytics-token";
        String stage3Json = mapper.writeValueAsString(Map.of(
            "derivatives", Map.of("pcr", 0.9),
            "news_and_consensus", Map.of(
                "analyst_consensus", "Buy",
                "recent_headlines", List.of(Map.of("title", "Saved headline"))
            )
        ));
        HttpResponse<String> stage3Response = httpResponse(tursoResult(
            List.of("enrichment_key", "enrichment_json", "fetched_at"),
            List.of(List.of(
                stage3CacheKey(
                    "NSE_EQ|ABC",
                    "ABC",
                    "NSE",
                    analyticsToken
                ),
                stage3Json,
                Instant.now().getEpochSecond()
            ))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metaResponse, rowResponse, stage3Response);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "libsql://example.turso.io",
                "test-only-token",
                analyticsToken,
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
        assertThat(enrichment.gateReason()).isEqualTo("Tech 15/22 • Low Rel Vol");
        assertThat(enrichment.dailyChangePercentage()).isEqualByComparingTo("1.25000000");
        assertThat(enrichment.oneMonthChangePercentage()).isEqualByComparingTo("2.50000000");
        assertThat(enrichment.threeMonthChangePercentage()).isEqualByComparingTo("7.50000000");
        assertThat(enrichment.fno()).isTrue();
        assertThat(enrichment.details().features())
            .containsEntry("last_price", 100.0)
            .containsEntry("atr_14", 2.5)
            .containsEntry("sma_20", 90.0);
        assertThat(enrichment.details().fundamentals())
            .containsEntry("values", Map.of("roe", 15.5));
        assertThat(enrichment.details().stage3Enrichment())
            .containsEntry("derivatives", Map.of("pcr", 0.9))
            .containsKey("news_and_consensus");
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
        featureNode.put("last_price", 100.0);
        featureNode.put("sma_20", 90.0);
        featureNode.put("rvol_20", 1.2);
        featureNode.put("rsi_14", 56.0);
        featureNode.put("sma_50", 90.0);
        featureNode.put("sma_200", 80.0);
        featureNode.put("ema_21", 95.0);
        featureNode.put("macd_line", 2.0);
        featureNode.put("macd_signal", 1.0);
        featureNode.put("macd_hist", 0.5);
        featureNode.put("bb_lower", 85.0);
        featureNode.put("adx_14", 25.0);
        featureNode.put("choppiness_14", 50.0);
        featureNode.put("mfi_14", 60.0);
        featureNode.put("vpt", 1.0);
        featureNode.put("stoch_k", 50.0);
        featureNode.put("roc_10", 1.0);
        featureNode.put("dist_52w_high_pct", -5.0);
        featureNode.put("above_vwap", false);
        featureNode.put("return_1d_pct", 1.25);
        featureNode.put("return_1m_pct", 2.5);
        featureNode.put("return_3m_pct", 7.5);
        payloadNode.putObject("scanner_fields")
            .put("horizon_tag", "SHORT + LONG")
            .put("history_bars", 50)
            .put("is_locked", false);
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
        HttpResponse<String> emptyHistoryResponse = httpResponse(tursoResult(
            List.of("instrument_key", "latest_close", "previous_close",
                "one_month_base_close", "three_month_base_close", "valid_bars"),
            List.of()
        ));
        String analyticsToken = "test-analytics-token";
        String enrichmentJson = mapper.writeValueAsString(Map.of(
            "derivatives", Map.of("status", "NOT_FNO"),
            "news_and_consensus", Map.of("status", "NO_DATA")
        ));
        double enrichmentFetchedAt =
            Instant.now().getEpochSecond() - 8 * 24 * 60 * 60;
        String activeToken = "test-active-token";
        String activeTokenFingerprint = sha256(activeToken);
        HttpResponse<String> enrichmentResponse = httpResponse(tursoResult(
            List.of("enrichment_key", "enrichment_json", "fetched_at"),
            List.of(List.of(
                stage3CacheKey("NSE_EQ|ABC", "ABC", "NSE", activeToken),
                enrichmentJson,
                enrichmentFetchedAt
            ))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(
                metadata,
                catalog,
                metadata,
                rowResponse,
                emptyHistoryResponse,
                enrichmentResponse,
                metadata,
                rowResponse,
                emptyHistoryResponse
            );
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "https://example.turso.io",
                "test-only-token",
                analyticsToken,
                100
            ),
            mapper,
            client
        );

        var publishedCatalog = repository.findPublishedEquityScannerCatalog();
        var publishedRows = repository.findPublishedEquityScannerRows(
            List.of("nse_eq:abc"),
            activeTokenFingerprint
        );
        var recalculatedRows = repository.findPublishedEquityScannerRows(
            List.of("nse_eq:abc"),
            activeTokenFingerprint,
            new JevEligibilityPolicy.Settings(
                true, 101.0,
                true, 0.75,
                true, 50_000.0,
                true, 18.0,
                true, 61.8,
                true, 4.0,
                true, 1.81,
                true, 25.0,
                50
            )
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
        assertThat(publishedRows.rows().getFirst().signalScore()).isEqualTo(93);
        assertThat(publishedRows.rows().getFirst().positiveChecks()).isEqualTo(17);
        assertThat(publishedRows.rows().getFirst().decision())
            .containsEntry("score", 93)
            .containsEntry("passed", true)
            .containsEntry("signal_tier", "STRONG_BUY");
        assertThat(publishedRows.rows().getFirst().dailyChangePct()).isEqualTo(1.25);
        assertThat(publishedRows.rows().getFirst().oneMonthChangePct()).isEqualTo(2.5);
        assertThat(publishedRows.rows().getFirst().threeMonthChangePct()).isEqualTo(7.5);
        assertThat(publishedRows.rows().getFirst().macroFetchedAt())
            .isEqualTo("2026-12-14T08:55:00+05:30");
        assertThat(publishedRows.rows().getFirst().enrichment())
            .containsEntry("cache_source", "TURSO_CACHE")
            .containsEntry("cache_fresh", false)
            .containsEntry("cache_lookup_status", "STALE")
            .containsEntry("derivatives", Map.of("status", "NOT_FNO"))
            .containsKey("fetched_at");
        assertThat(recalculatedRows.rows()).hasSize(1);
        assertThat(recalculatedRows.rows().getFirst().stage2Passed()).isFalse();
        assertThat(recalculatedRows.rows().getFirst().gateReason()).isEqualTo("Price < \u20B9101");
    }

    @Test
    void retainsStage3RecordsWhenALaterCacheBatchFails() throws Exception {
        int rowCount = 401;
        String analyticsToken = "test-analytics-token";
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metadata = httpResponse(tursoResult(
            List.of("active_batch_id", "published_at_ist", "total_symbols", "stats_json"),
            List.of(List.of("batch-20261214", "2026-12-14T09:00:00+05:30", rowCount, "{}"))
        ));
        List<String> instrumentKeys = new ArrayList<>();
        List<List<Object>> sourceRows = new ArrayList<>();
        for (int index = 0; index < rowCount; index++) {
            String ticker = "T" + String.format(Locale.ROOT, "%04d", index);
            String instrumentKey = "NSE_EQ|TEST" + String.format(Locale.ROOT, "%04d", index);
            instrumentKeys.add(instrumentKey);
            var payload = mapper.createObjectNode();
            payload.putObject("instrument")
                .put("instrument_key", instrumentKey)
                .put("symbol", ticker);
            payload.putObject("quote")
                .put("last_price", 100.0)
                .put("change_pct", 1.25)
                .put("timestamp", "2026-12-14T09:00:00+05:30");
            var features = payload.putObject("features");
            features.put("last_price", 100.0);
            features.put("sma_20", 90.0);
            features.put("sma_50", 90.0);
            features.put("sma_200", 80.0);
            features.put("ema_21", 95.0);
            features.put("macd_line", 2.0);
            features.put("macd_signal", 1.0);
            features.put("macd_hist", 0.5);
            features.put("rsi_14", 56.0);
            features.put("bb_lower", 85.0);
            features.put("adx_14", 25.0);
            features.put("choppiness_14", 50.0);
            features.put("mfi_14", 60.0);
            features.put("vpt", 1.0);
            features.put("rvol_20", 1.5);
            features.put("stoch_k", 50.0);
            features.put("roc_10", 1.0);
            features.put("dist_52w_high_pct", -5.0);
            payload.putObject("decision").put("passed", true);
            payload.put("history_bars", 269);
            payload.set(
                "macro",
                mapper.valueToTree(Map.of("^NSEI", Map.of("close", 24_000.0)))
            );
            payload.put("macro_fetched_at", "2026-12-14T08:55:00+05:30");
            sourceRows.add(java.util.Arrays.asList(
                instrumentKey, ticker, "NSE", "Industrials", 1, 100.0, 1.25,
                0.1, 100_000.0, 80_000.0, 25.0, 50.0, 7.0, 3.2, 4.0, 15,
                "SHORT + LONG", 1.25, 2.5, 7.5, 0,
                mapper.writeValueAsString(payload),
                "2026-12-14T09:00:00+05:30"
            ));
        }
        List<String> rowColumns = List.of(
            "instrument_key", "ticker", "exchange", "sector", "is_fno", "ltp",
            "change_pct", "spread_pct", "volume", "turnover_20d", "adx_14",
            "choppiness_14", "piotroski_f", "altman_z", "promoter_pledge_pct",
            "positive_checks", "horizon_tag", "return_1d_pct", "return_1m_pct",
            "return_3m_pct", "is_locked", "row_payload_json", "updated_at"
        );
        HttpResponse<String> firstRows = httpResponse(tursoResult(
            rowColumns,
            sourceRows.subList(0, 400)
        ));
        HttpResponse<String> lastRows = httpResponse(tursoResult(
            rowColumns,
            sourceRows.subList(400, rowCount)
        ));
        double fetchedAt = Instant.now().getEpochSecond() - 60;
        String cachedPayload = mapper.writeValueAsString(Map.of(
            "derivatives", Map.of("status", "OK"),
            "news_and_consensus", Map.of("status", "NO_DATA")
        ));
        HttpResponse<String> firstCacheBatch = httpResponse(tursoResult(
            List.of("enrichment_key", "enrichment_json", "fetched_at"),
            List.of(
                List.of(
                    stage3CacheKey(instrumentKeys.getFirst(), "T0000", "NSE", analyticsToken),
                    cachedPayload,
                    fetchedAt
                ),
                List.of(
                    stage3CacheKey(instrumentKeys.get(1), "T0001", "NSE", analyticsToken),
                    cachedPayload,
                    Instant.now().plusSeconds(3600).getEpochSecond()
                )
            )
        ));
        HttpResponse<String> failedCacheBatch = mock(HttpResponse.class);
        when(failedCacheBatch.statusCode()).thenReturn(503);
        when(failedCacheBatch.body()).thenReturn("cache unavailable");
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metadata, firstRows, lastRows, firstCacheBatch, failedCacheBatch);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "https://example.turso.io",
                "test-only-token",
                analyticsToken,
                500
            ),
            mapper,
            client
        );

        var result = repository.findPublishedEquityScannerRows(instrumentKeys);

        assertThat(result.status()).isEqualTo("PARTIAL");
        assertThat(result.message()).contains("Stage 3 cache lookup was incomplete");
        var cachedRow = result.rows().stream()
            .filter(row -> row.ticker().equals("T0000"))
            .findFirst()
            .orElseThrow();
        assertThat(cachedRow.enrichment())
            .containsEntry("cache_source", "TURSO_CACHE")
            .containsEntry("cache_fresh", true)
            .containsEntry("cache_lookup_status", "FOUND")
            .containsEntry("derivatives", Map.of("status", "OK"));
        var unavailableRow = result.rows().stream()
            .filter(row -> row.ticker().equals("T0400"))
            .findFirst()
            .orElseThrow();
        assertThat(unavailableRow.enrichment())
            .containsEntry("cache_lookup_status", "UNAVAILABLE");
        var invalidTimestampRow = result.rows().stream()
            .filter(row -> row.ticker().equals("T0001"))
            .findFirst()
            .orElseThrow();
        assertThat(invalidTimestampRow.enrichment())
            .containsEntry("cache_lookup_status", "INVALID_TIMESTAMP");
        var missingRow = result.rows().stream()
            .filter(row -> row.ticker().equals("T0002"))
            .findFirst()
            .orElseThrow();
        assertThat(missingRow.enrichment())
            .containsEntry("cache_lookup_status", "MISSING");

        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(5)).send(requests.capture(), any());
        assertThat(requests.getAllValues()).allSatisfy(request -> {
            try {
                JsonNode body = mapper.readTree(readRequestBody(request));
                String sql = body.path("requests").get(0).path("stmt").path("sql").asText();
                assertThat(sql.stripLeading().toUpperCase(Locale.ROOT)).startsWith("SELECT ");
            } catch (Exception exception) {
                throw new AssertionError("Could not inspect read-only repository query.", exception);
            }
        });
    }

    @Test
    void fillsMissingPublishedMacroFromTheSharedStage0Cache() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metadata = httpResponse(tursoResult(
            List.of("active_batch_id", "published_at_ist", "total_symbols", "stats_json"),
            List.of(List.of("batch-20261214", "2026-12-14T09:00:00+05:30", 1, "{}"))
        ));
        var payloadNode = mapper.createObjectNode();
        payloadNode.putObject("quote")
            .put("last_price", 100.0)
            .put("change_pct", 1.25)
            .put("timestamp", "2026-12-14T09:00:00+05:30");
        payloadNode.putObject("features").put("rvol_20", 1.2);
        payloadNode.putObject("decision").put("passed", true);
        String rowPayload = mapper.writeValueAsString(payloadNode);
        HttpResponse<String> rowResponse = httpResponse(tursoResult(
            List.of(
                "instrument_key", "ticker", "exchange", "sector", "is_fno", "ltp",
                "change_pct", "spread_pct", "volume", "turnover_20d", "adx_14",
                "choppiness_14", "piotroski_f", "altman_z", "promoter_pledge_pct",
                "positive_checks", "horizon_tag", "return_1d_pct", "return_1m_pct",
                "return_3m_pct", "is_locked", "row_payload_json", "updated_at"
            ),
            List.of(java.util.Arrays.asList(
                "NSE_EQ|INE000A01001", "ABC", "NSE", "Technology", 0, 100.0,
                1.25, 0.2, 100_000.0, 80_000.0, 25.0, 40.0, 7.0, 3.2, 0.0,
                15, "SHORT + LONG", 1.25, 2.5, 7.5, 0, rowPayload,
                "2026-12-14T09:00:00+05:30"
            ))
        ));
        Map<String, Object> macro = Map.of(
            "BZ=F", Map.of("close", 95.44, "observed_at", "2026-11-27T00:00:00+05:30"),
            "GC=F", Map.of("close", 3_640.0, "observed_at", "2026-11-27T00:00:00+05:30"),
            "INR=X", Map.of("close", 92.99, "observed_at", "2026-11-28T00:00:00+05:30"),
            "^INDIAVIX", Map.of("close", 16.55, "observed_at", "2026-11-27T00:00:00+05:30"),
            "^NSEI", Map.of(
                "close", 25_611.35,
                "dma_200", 24_110.25,
                "observed_at", "2026-11-27T00:00:00+05:30"
            )
        );
        String stage0Payload = mapper.writeValueAsString(Map.of(
            "macro", macro,
            "macro_updated_at", 1_800_000_000L
        ));
        HttpResponse<String> stage0Cache = httpResponse(tursoResult(
            List.of("universe_snapshot_json"),
            List.of(List.of(stage0Payload))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metadata, rowResponse, stage0Cache);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        var result = repository.findPublishedEquityScannerRows(
            List.of("NSE_EQ|INE000A01001")
        );

        assertThat(result.status()).isEqualTo("AVAILABLE");
        assertThat(result.rows()).hasSize(1);
        var row = result.rows().getFirst();
        assertThat(row.macro()).containsKeys("BZ=F", "GC=F", "INR=X", "^INDIAVIX", "^NSEI");
        assertThat(row.macro().get("^NSEI"))
            .isEqualTo(Map.of(
                "close", 25_611.35,
                "dma_200", 24_110.25,
                "observed_at", "2026-11-27T00:00:00+05:30"
            ));
        assertThat(row.macroFetchedAt()).isEqualTo(1_800_000_000);
    }

    @SuppressWarnings("unchecked")
    @Test
    void calculatesMissingPublishedReturnsFromCachedDailyHistory() throws Exception {
        record ReturnFixture(
            String ticker,
            String instrumentKey,
            double price,
            double latestClose,
            double previousClose,
            double monthBaseClose,
            double quarterBaseClose,
            String quoteTimestamp
        ) { }

        List<ReturnFixture> fixtures = List.of(
            new ReturnFixture(
                "ZENSARTECH", "NSE_EQ|INE520A01027", 583.45,
                587.75, 593.0, 553.45, 436.95, "2026-12-14T09:45:06.114+05:30"
            ),
            new ReturnFixture(
                "TCS", "NSE_EQ|INE467B01029", 2628.7,
                2646.6, 2670.1, 2472.1, 2208.0, "2026-12-14T09:45:06.114+05:30"
            ),
            new ReturnFixture(
                "TECHM", "NSE_EQ|INE669C01036", 959.25,
                955.5, 947.8, 894.2, 754.0, "2026-12-14T09:45:05.848+05:30"
            )
        );
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> metadata = httpResponse(tursoResult(
            List.of("active_batch_id", "published_at_ist", "total_symbols", "stats_json"),
            List.of(List.of("batch-20261214", "2026-12-14 09:47:28.505+05:30", 3, "{}"))
        ));
        List<List<Object>> sourceRows = new ArrayList<>();
        List<List<Object>> historyRows = new ArrayList<>();
        for (ReturnFixture fixture : fixtures) {
            var payload = mapper.createObjectNode();
            payload.putObject("quote")
                .put("last_price", fixture.price())
                .put("close", fixture.price())
                .put("change_pct", 0.0)
                .put("timestamp", fixture.quoteTimestamp());
            payload.putObject("features");
            payload.putObject("scanner_fields");
            payload.putObject("decision").put("passed", true);
            sourceRows.add(java.util.Arrays.asList(
                fixture.instrumentKey(), fixture.ticker(), "NSE", "Technology", 0,
                fixture.price(), 0.0, 15, "SHORT + LONG", null, null, null,
                mapper.writeValueAsString(payload), "2026-12-14 09:47:28.505+05:30"
            ));
            historyRows.add(List.of(
                fixture.instrumentKey(),
                fixture.latestClose(),
                fixture.previousClose(),
                fixture.monthBaseClose(),
                fixture.quarterBaseClose(),
                269
            ));
        }
        HttpResponse<String> rows = httpResponse(tursoResult(
            List.of(
                "instrument_key", "ticker", "exchange", "sector", "is_fno", "ltp",
                "change_pct", "positive_checks", "horizon_tag", "return_1d_pct",
                "return_1m_pct", "return_3m_pct", "row_payload_json", "updated_at"
            ),
            sourceRows
        ));
        HttpResponse<String> history = httpResponse(tursoResult(
            List.of(
                "instrument_key", "latest_close", "previous_close",
                "one_month_base_close", "three_month_base_close", "valid_bars"
            ),
            historyRows
        ));
        String stage0Payload = mapper.writeValueAsString(Map.of(
            "macro",
            Map.of(
                "BZ=F",
                Map.of("close", 95.44, "observed_at", "2026-11-27T00:00:00+05:30")
            ),
            "macro_updated_at",
            1_800_000_000L
        ));
        HttpResponse<String> stage0Cache = httpResponse(tursoResult(
            List.of("universe_snapshot_json"),
            List.of(List.of(stage0Payload))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(metadata, rows, stage0Cache, history);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client
        );

        var result = repository.findPublishedEquityScannerRows(
            fixtures.stream().map(ReturnFixture::instrumentKey).toList()
        );

        assertThat(result.status()).isEqualTo("AVAILABLE");
        assertThat(result.batchId()).isEqualTo("batch-20261214");
        assertThat(result.rows()).hasSize(3);
        for (ReturnFixture fixture : fixtures) {
            var row = result.rows().stream()
                .filter(candidate -> candidate.ticker().equals(fixture.ticker()))
                .findFirst()
                .orElseThrow();
            assertThat(row.dailyChangePct()).isCloseTo(
                (fixture.latestClose() - fixture.previousClose())
                    / fixture.previousClose() * 100,
                org.assertj.core.data.Offset.offset(0.0000001)
            );
            assertThat(row.oneMonthChangePct()).isCloseTo(
                (fixture.price() - fixture.monthBaseClose())
                    / fixture.monthBaseClose() * 100,
                org.assertj.core.data.Offset.offset(0.0000001)
            );
            assertThat(row.threeMonthChangePct()).isCloseTo(
                (fixture.price() - fixture.quarterBaseClose())
                    / fixture.quarterBaseClose() * 100,
                org.assertj.core.data.Offset.offset(0.0000001)
            );
            assertThat(row.updatedAt()).isEqualTo("2026-12-14 09:47:28.505+05:30");
            assertThat(row.quote().get("timestamp")).isEqualTo(fixture.quoteTimestamp());
        }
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

    @Test
    void cachesSuccessfulLocalResearchReadsByQueryAndParameters() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> first = httpResponse(tursoResult(
            List.of("ticker"),
            List.of(List.of("ABC"))
        ));
        HttpResponse<String> second = httpResponse(tursoResult(
            List.of("ticker"),
            List.of(List.of("XYZ"))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(first, second);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client,
            localEnvironment()
        );

        assertThat(repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        ).get(0).path("ticker").asText()).isEqualTo("ABC");
        assertThat(repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        ).get(0).path("ticker").asText()).isEqualTo("ABC");
        assertThat(repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("XYZ")
        ).get(0).path("ticker").asText()).isEqualTo("XYZ");
        assertThat(repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        ).get(0).path("ticker").asText()).isEqualTo("ABC");

        verify(client, times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void doesNotCacheResearchReadsOutsideLocalProfile() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = httpResponse(tursoResult(List.of(), List.of()));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response, response);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client,
            new MockEnvironment()
        );

        repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        );
        repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        );

        verify(client, times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void retriesFailedLocalResearchReadsInsteadOfCachingFailure() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> failed = mock(HttpResponse.class);
        when(failed.statusCode()).thenReturn(503);
        when(failed.body()).thenReturn("provider unavailable");
        HttpResponse<String> recovered = httpResponse(tursoResult(
            List.of("ticker"),
            List.of(List.of("ABC"))
        ));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenReturn(failed, recovered);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client,
            true
        );

        assertThatThrownBy(() -> repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        )).isInstanceOf(Exception.class);
        assertThat(repository.executeRead(
            "scanner-features",
            "SELECT ticker FROM research WHERE ticker = ?",
            List.of("ABC")
        ).get(0).path("ticker").asText()).isEqualTo("ABC");

        verify(client, times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void sharesConcurrentIdenticalLocalResearchReads() throws Exception {
        HttpClient client = mock(HttpClient.class);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        AtomicInteger requestCount = new AtomicInteger();
        HttpResponse<String> response = httpResponse(tursoResult(List.of("ticker"), List.of()));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenAnswer(invocation -> {
                requestCount.incrementAndGet();
                requestStarted.countDown();
                if (!releaseRequest.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release test response.");
                }
                return response;
            });
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties("https://example.turso.io", "test-only-token", 100),
            mapper,
            client,
            true
        );
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch secondCallStarted = new CountDownLatch(1);
        AtomicReference<Thread> secondThread = new AtomicReference<>();
        try {
            Future<?> firstCall = executor.submit(
                () -> repository.executeRead(
                    "scanner-features",
                    "SELECT ticker FROM research WHERE ticker = ?",
                    List.of("ABC")
                )
            );
            assertThat(requestStarted.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> secondCall = executor.submit(() -> {
                secondThread.set(Thread.currentThread());
                secondCallStarted.countDown();
                return repository.executeRead(
                    "scanner-features",
                    "SELECT ticker FROM research WHERE ticker = ?",
                    List.of("ABC")
                );
            });
            assertThat(secondCallStarted.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (secondThread.get().getState() == Thread.State.RUNNABLE
                && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertThat(secondThread.get().getState())
                .isIn(Thread.State.WAITING, Thread.State.TIMED_WAITING);
            assertThat(requestCount.get()).isEqualTo(1);

            releaseRequest.countDown();
            firstCall.get(5, TimeUnit.SECONDS);
            secondCall.get(5, TimeUnit.SECONDS);
        } finally {
            releaseRequest.countDown();
            executor.shutdownNow();
        }

        verify(client, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    private HttpResponse<String> httpResponse(String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(body);
        return response;
    }

    private MockEnvironment localEnvironment() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("local");
        return environment;
    }

    private String readRequestBody(HttpRequest request) throws Exception {
        CompletableFuture<String> completedBody = new CompletableFuture<>();
        StringBuilder body = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer value) {
                body.append(StandardCharsets.UTF_8.decode(value));
            }

            @Override
            public void onError(Throwable error) {
                completedBody.completeExceptionally(error);
            }

            @Override
            public void onComplete() {
                completedBody.complete(body.toString());
            }
        });
        return completedBody.get(5, TimeUnit.SECONDS);
    }

    private String stage3CacheKey(
        String instrumentKey,
        String symbol,
        String exchange,
        String accessToken
    ) throws Exception {
        String tokenFingerprint = sha256(accessToken);
        return sha256(String.join("\n",
            instrumentKey.trim().toUpperCase(Locale.ROOT).replace(":", "|"),
            symbol.trim().toUpperCase(Locale.ROOT),
            exchange.trim().toUpperCase(Locale.ROOT),
            tokenFingerprint
        ));
    }

    private String sha256(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte item : digest) {
            result.append(String.format("%02x", item));
        }
        return result.toString();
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
