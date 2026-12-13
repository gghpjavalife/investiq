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
import java.util.List;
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
}
