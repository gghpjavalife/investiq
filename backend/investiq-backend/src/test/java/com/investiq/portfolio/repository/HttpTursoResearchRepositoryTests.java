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
import java.util.List;
import org.junit.jupiter.api.Test;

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
    void verifiesNineHoldingLiveRowsWhenAuthorizedTursoIsPresent() {
        String databaseUrl = System.getenv("TURSO_PRIMARY_DB_URL");
        String authToken = System.getenv("TURSO_AUTH_TOKEN");
        if (databaseUrl == null || databaseUrl.isBlank()
            || authToken == null || authToken.isBlank()) {
            return;
        }
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                databaseUrl,
                authToken,
                System.getenv("UPSTOX_ANALYTICS_TOKEN"),
                100
            ),
            mapper
        );
        List<HoldingResearchIdentity> identities = List.of(
            new HoldingResearchIdentity("BSE", "NSE", null),
            new HoldingResearchIdentity("GRSE", "NSE", null),
            new HoldingResearchIdentity("COFORGE", "NSE", null),
            new HoldingResearchIdentity("FORCEMOT", "NSE", null),
            new HoldingResearchIdentity("UJJIVANSFB", "NSE", null),
            new HoldingResearchIdentity("SUZLON", "NSE", null),
            new HoldingResearchIdentity("SMLMAH", "NSE", null),
            new HoldingResearchIdentity("SBC", "NSE", null),
            new HoldingResearchIdentity("POLYCAB", "NSE", null)
        );

        var result = repository.findForResearchIdentities(identities);

        assertThat(result).hasSize(9);
        assertThat(result.get("BSE").action()).isEqualTo("BUY");
        assertThat(result.get("GRSE").action()).isEqualTo("BUY");
        assertThat(result.get("COFORGE").action()).isEqualTo("TRIM / EXIT");
        assertThat(result.get("BSE").researchPublishedAt()).isNotBlank();
        assertThat(result.get("BSE").researchUpdatedAt()).isNotBlank();
    }

    @Test
    void returnsNoDataWhenTursoIsNotConfigured() throws Exception {
        HttpClient client = mock(HttpClient.class);
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(null, null, 100),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC"))).isEmpty();
    }

    @Test
    void providerFailureProducesMissingRecordsWithoutFabrication() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new java.io.IOException("provider unavailable"));
        var repository = new HttpTursoResearchRepository(
            new TursoResearchProperties(
                "https://example.turso.io",
                "test-only-token",
                100
            ),
            mapper,
            client
        );

        assertThat(repository.findForHoldings(List.of("ABC"))).isEmpty();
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
