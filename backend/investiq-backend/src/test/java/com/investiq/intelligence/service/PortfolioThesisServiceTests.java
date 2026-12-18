package com.investiq.intelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.intelligence.dto.EquityThesisRequest;
import com.investiq.intelligence.dto.EquityThesisBatchRequest;
import com.investiq.intelligence.dto.PortfolioThesisRequest;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.CachedEquityThesis;
import com.investiq.portfolio.model.PublishedEquityScannerListing;
import com.investiq.portfolio.model.PublishedEquityScannerRow;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.portfolio.repository.TursoResearchRepository;
import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class PortfolioThesisServiceTests {
    private static final String VALID_RESPONSE = """
        {
          "portfolio_health_summary":"Review supplied holdings.",
          "top3_concentration_pct":0,
          "sector_exposure":[],
          "cash_deployment_guidance":"Review cash before any decision.",
          "action_plan":[
            {"symbol":"ABC","action":"HOLD","confidence_pct":70,"rationale":"Supplied data only."}
          ]
        }
        """;
    private final AiProviderAdapter analysisProvider = mock(AiProviderAdapter.class);
    private final AiCredentialProvider credentials = mock(AiCredentialProvider.class);
    private final GeminiPortfolioThesisProvider gemini =
        mock(GeminiPortfolioThesisProvider.class);
    private final TursoResearchRepository researchRepository =
        mock(TursoResearchRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AiResponseNormalizer normalizer =
        new AiResponseNormalizer(objectMapper, new RiskAssessmentService());
    private final IntelligenceAnalysisService service = new IntelligenceAnalysisService(
        analysisProvider,
        normalizer,
        credentials,
        gemini
    );
    private final IntelligenceAnalysisService equityService =
        new IntelligenceAnalysisService(
            analysisProvider,
            normalizer,
            credentials,
            gemini,
            objectMapper,
            researchRepository
        );
    private final VerifiedOwnerScope localOwner = new AuthenticatedOwnerResolver("local")
        .resolveScope(new PreAuthenticatedAuthenticationToken(
            "local-user", "", AuthorityUtils.NO_AUTHORITIES
        ));
    private JsonNode payload;

    private static final String VALID_EQUITY_RESPONSE = """
        {
          "symbol":"ABC",
          "stance":"HOLD",
          "confidence_score":0.55,
          "time_horizon":"SWING_1_5D",
          "entry_price":100,
          "stop_loss":95,
          "target_price":110,
          "executive_thesis":"Wait for confirmation from the supplied snapshot.",
          "bull_catalysts":["Positive technical trend"],
          "bear_risks":["News and derivatives are unavailable"],
          "data_gap_warnings":[]
        }
        """;

    @BeforeEach
    void setUp() throws Exception {
        payload = objectMapper.readTree("""
            {"holdings":[{"symbol":"ABC"}],"portfolio_metrics":{}}
            """);
        when(researchRepository.tryAcquireEquityThesisLease(
            anyString(),
            anyString(),
            anyLong(),
            anyLong()
        )).thenReturn(true);
        when(gemini.generate(any(JsonNode.class), any(char[].class), eq("gemini-3.8-flash")))
            .thenReturn(VALID_RESPONSE);
    }

    @Test
    void oneTimeCredentialIsUsedForTheMockedRequestAndNeverResolvedOrStored() {
        char[] oneTimeKey = "synthetic-gemini-one-request-key".toCharArray();
        service.portfolioThesis(localOwner, new PortfolioThesisRequest(
            null,
            "GEMINI",
            "gemini-3.8-flash",
            oneTimeKey,
            payload
        ));

        assertThat(oneTimeKey).contains('\0');
        verify(gemini).generate(any(JsonNode.class), any(char[].class), eq("gemini-3.8-flash"));
        verify(credentials, never()).resolve(any(), any(), any());
        verify(credentials, never()).store(any(), any(), any(), any(), eq(true));
    }

    @Test
    void usesAnOwnerScopedSavedCredentialWhenNoOneTimeKeyIsProvided() {
        char[] savedValue = "synthetic-saved-gemini-key".toCharArray();
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(savedValue)));

        JsonNode result = service.portfolioThesis(localOwner, new PortfolioThesisRequest(
            CONFIGURATION_ID,
            "GEMINI",
            "gemini-3.8-flash",
            null,
            payload
        ));

        assertThat(result.path("action_plan").get(0).path("symbol").textValue())
            .isEqualTo("ABC");
        verify(credentials).resolve(localOwner, CONFIGURATION_ID, "GEMINI");
    }

    @Test
    void rejectsUnsupportedProviderMissingCredentialAndSharedStorageScope() {
        assertThatThrownBy(() -> service.portfolioThesis(localOwner, new PortfolioThesisRequest(
            null,
            "OPENAI",
            "gpt-4o-mini",
            "synthetic-key".toCharArray(),
            payload
        ))).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("Gemini provider only");

        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.portfolioThesis(localOwner, new PortfolioThesisRequest(
            CONFIGURATION_ID,
            "GEMINI",
            "gemini-3.8-flash",
            null,
            payload
        ))).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("No usable Gemini key");

        VerifiedOwnerScope sharedOwner = new AuthenticatedOwnerResolver("oidc")
            .resolveScope(new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic")
                    .header("alg", "RS256")
                    .issuer("https://issuer.example")
                    .subject("owner")
                    .build(),
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                "owner"
            ));
        assertThatThrownBy(() -> service.portfolioThesis(sharedOwner, new PortfolioThesisRequest(
            null,
            "GEMINI",
            "gemini-3.8-flash",
            "synthetic-key".toCharArray(),
            payload
        ))).isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("only in local mode");
    }

    @Test
    void rejectsResponseThatDoesNotCoverAllHoldings() {
        when(gemini.generate(any(JsonNode.class), any(char[].class), eq("gemini-3.8-flash")))
            .thenReturn(VALID_RESPONSE.replace("\"symbol\":\"ABC\"", "\"symbol\":\"OTHER\""));

        assertThatThrownBy(() -> service.portfolioThesis(localOwner, new PortfolioThesisRequest(
            null,
            "GEMINI",
            "gemini-3.8-flash",
            "synthetic-key".toCharArray(),
            payload
        ))).isInstanceOf(AiResponseException.class)
            .hasMessageContaining("did not cover each holding exactly once");
    }

    @Test
    void equityThesisUsesPublishedPassedRowAndOwnerScopedCredential() throws Exception {
        stubPublishedRow(scannerRow(
            true,
            false,
            Instant.now().minusSeconds(30)
        ));
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(gemini.generateEquityThesis(
            any(JsonNode.class),
            any(char[].class),
            eq("gemini-3.8-flash")
        )).thenReturn(VALID_EQUITY_RESPONSE);
        ArgumentCaptor<JsonNode> payloadCaptor = ArgumentCaptor.forClass(JsonNode.class);
        ArgumentCaptor<char[]> keyCaptor = ArgumentCaptor.forClass(char[].class);

        JsonNode result = equityService.equityThesis(
            localOwner,
            new EquityThesisRequest(
                "NSE_EQ:ABC",
                CONFIGURATION_ID,
                "GEMINI",
                "gemini-3.8-flash"
            )
        );

        assertThat(result.path("symbol").textValue()).isEqualTo("ABC");
        verify(credentials).resolve(localOwner, CONFIGURATION_ID, "GEMINI");
        verify(gemini).generateEquityThesis(
            payloadCaptor.capture(),
            keyCaptor.capture(),
            eq("gemini-3.8-flash")
        );
        assertThat(payloadCaptor.getValue().path("instrument_key").textValue())
            .isEqualTo("NSE_EQ|ABC");
        assertThat(payloadCaptor.getValue().path("screened_candidates").size()).isEqualTo(1);
        assertThat(fieldNames(payloadCaptor.getValue())).containsExactly(
            "instrument_key",
            "symbol",
            "exchange",
            "macro_anchors",
            "live_quote",
            "technical_features",
            "gatekeeper_summary",
            "fundamentals",
            "screened_candidates",
            "data_staleness_seconds",
            "missing_data_caveats"
        );
        assertThat(fieldNames(payloadCaptor.getValue().path("data_staleness_seconds")))
            .containsExactly(
                "stage0_macro_age_s",
                "stage1_quote_age_s",
                "stage3_enrichment_age_s"
            );
        assertThat(payloadCaptor.getValue().path("gatekeeper_summary").path("reject_reasons"))
            .isEqualTo(objectMapper.createArrayNode());
        assertThat(payloadCaptor.getValue().get("derivatives")).isNull();
        assertThat(payloadCaptor.getValue().get("news_and_consensus")).isNull();
        assertThat(keyCaptor.getValue()).contains('\0');
    }

    @Test
    void equityThesisMatchesPythonGapWarningWhenEnrichmentTimestampIsNull() {
        stubPublishedRow(scannerRow(
            "ABC",
            true,
            true,
            false,
            Instant.now().minusSeconds(30),
            true,
            false
        ));
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(gemini.generateEquityThesis(
            any(JsonNode.class),
            any(char[].class),
            eq("gemini-3.8-flash")
        )).thenReturn(VALID_EQUITY_RESPONSE);
        ArgumentCaptor<JsonNode> payloadCaptor = ArgumentCaptor.forClass(JsonNode.class);

        equityService.equityThesis(
            localOwner,
            new EquityThesisRequest(
                "NSE_EQ|ABC",
                CONFIGURATION_ID,
                "GEMINI",
                "gemini-3.8-flash"
            )
        );

        verify(gemini).generateEquityThesis(
            payloadCaptor.capture(),
            any(char[].class),
            eq("gemini-3.8-flash")
        );
        assertThat(payloadCaptor.getValue().path("missing_data_caveats").toString())
            .contains(
                "Stage 3 data is not enriched in DB yet; do not infer options, analyst "
                    + "consensus, or recent headlines."
            );
    }

    @Test
    void equityThesisRejectsUnpassedRowsAndMarksStaleQuotesAsCaveats() {
        stubPublishedRow(scannerRow(
            false,
            false,
            Instant.now().minusSeconds(30)
        ));

        assertThatThrownBy(() -> equityService.equityThesis(
            localOwner,
            new EquityThesisRequest("NSE_EQ|ABC", CONFIGURATION_ID, "GEMINI", null)
        )).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("passed the Stage 2");
        verify(credentials, never()).resolve(any(), any(), any());
        verify(gemini, never()).generateEquityThesis(any(), any(), any());

        clearInvocations(researchRepository, credentials, gemini);
        stubPublishedRow(scannerRow(
            true,
            false,
            Instant.now().minusSeconds(901)
        ));
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(gemini.generateEquityThesis(
            any(JsonNode.class),
            any(char[].class),
            eq("gemini-3.8-flash")
        )).thenReturn(VALID_EQUITY_RESPONSE);

        JsonNode staleResult = equityService.equityThesis(
            localOwner,
            new EquityThesisRequest("NSE_EQ|ABC", CONFIGURATION_ID, "GEMINI", null)
        );
        assertThat(staleResult.path("data_gap_warnings").toString())
            .contains("STAGE1_QUOTE_STALE");
    }

    @Test
    void equityThesisRequiresThePublishedJevDecisionToPass() {
        stubPublishedRow(scannerRow(
            "ABC",
            true,
            false,
            false,
            Instant.now().minusSeconds(30)
        ));

        assertThatThrownBy(() -> equityService.equityThesis(
            localOwner,
            new EquityThesisRequest("NSE_EQ|ABC", CONFIGURATION_ID, "GEMINI", null)
        )).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("passed the Stage 2");
        verify(credentials, never()).resolve(any(), any(), any());
        verify(gemini, never()).generateEquityThesis(any(), any(), any());
    }

    @Test
    void equityThesisRequiresPublishedTechnicalFeatures() {
        stubPublishedRow(scannerRow(
            "ABC",
            true,
            true,
            false,
            Instant.now().minusSeconds(30),
            false
        ));

        assertThatThrownBy(() -> equityService.equityThesis(
            localOwner,
            new EquityThesisRequest("NSE_EQ|ABC", CONFIGURATION_ID, "GEMINI", null)
        )).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("passed the Stage 2");
        verify(credentials, never()).resolve(any(), any(), any());
        verify(gemini, never()).generateEquityThesis(any(), any(), any());
    }

    @Test
    void equityThesisRejectsCircuitLockedRowsBeforeResolvingCredentials() {
        stubPublishedRow(scannerRow(
            true,
            true,
            Instant.now().minusSeconds(30)
        ));

        assertThatThrownBy(() -> equityService.equityThesis(
            localOwner,
            new EquityThesisRequest("NSE_EQ|ABC", CONFIGURATION_ID, "GEMINI", null)
        )).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("circuit-locked");
        verify(credentials, never()).resolve(any(), any(), any());
        verify(gemini, never()).generateEquityThesis(any(), any(), any());
    }

    @Test
    void equityThesisBatchKeepsJevFailuresPerStockAndOnlySendsPassedPeers()
        throws Exception {
        stubPublishedRows(
            scannerRow("ABC", true, false, Instant.now().minusSeconds(30)),
            scannerRow("XYZ", false, false, Instant.now().minusSeconds(30))
        );
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(gemini.generateEquityThesis(
            any(JsonNode.class),
            any(char[].class),
            eq("gemini-3.8-flash")
        )).thenReturn(VALID_EQUITY_RESPONSE);
        ArgumentCaptor<JsonNode> payloadCaptor = ArgumentCaptor.forClass(JsonNode.class);

        var result = equityService.equityThesisBatch(
            localOwner,
            new EquityThesisBatchRequest(
                List.of("NSE_EQ|ABC", "NSE_EQ|XYZ"),
                List.of("NSE_EQ|ABC", "NSE_EQ|XYZ"),
                CONFIGURATION_ID,
                "GEMINI",
                "gemini-3.8-flash"
            )
        );

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.completed()).isEqualTo(2);
        assertThat(result.results()).hasSize(1);
        assertThat(result.failures()).hasSize(1);
        assertThat(result.failures().getFirst().instrumentKey()).isEqualTo("NSE_EQ|XYZ");
        verify(gemini).generateEquityThesis(
            payloadCaptor.capture(),
            any(char[].class),
            eq("gemini-3.8-flash")
        );
        assertThat(payloadCaptor.getValue().path("screened_candidates").size()).isEqualTo(1);
    }

    @Test
    void equityThesisBatchKeepsTheFullEligiblePeerListForRequestedStocks()
        throws Exception {
        stubPublishedRows(
            scannerRow("ABC", true, false, Instant.now().minusSeconds(30)),
            scannerRow("XYZ", true, false, Instant.now().minusSeconds(30))
        );
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(gemini.generateEquityThesis(
            any(JsonNode.class),
            any(char[].class),
            eq("gemini-3.8-flash")
        )).thenReturn(VALID_EQUITY_RESPONSE);
        ArgumentCaptor<JsonNode> payloadCaptor = ArgumentCaptor.forClass(JsonNode.class);

        var result = equityService.equityThesisBatch(
            localOwner,
            new EquityThesisBatchRequest(
                List.of("NSE_EQ|ABC", "NSE_EQ|XYZ"),
                List.of("NSE_EQ|ABC"),
                CONFIGURATION_ID,
                "GEMINI",
                "gemini-3.8-flash"
            )
        );

        assertThat(result.results()).hasSize(1);
        assertThat(result.failures()).isEmpty();
        verify(gemini).generateEquityThesis(
            payloadCaptor.capture(),
            any(char[].class),
            eq("gemini-3.8-flash")
        );
        assertThat(payloadCaptor.getValue().path("screened_candidates").size()).isEqualTo(2);
        assertThat(payloadCaptor.getValue().path("technical_features").path("rvol_20").asDouble())
            .isEqualTo(1.2);
        assertThat(payloadCaptor.getValue().path("screened_candidates").get(0)
            .path("rsi_14").asDouble()).isEqualTo(56.0);
    }

    @Test
    void equityThesisBatchUsesFreshPublishedCacheWithoutCallingGemini() throws Exception {
        stubPublishedRow(scannerRow(
            true,
            false,
            Instant.now().minusSeconds(30)
        ));
        when(credentials.resolve(localOwner, CONFIGURATION_ID, "GEMINI"))
            .thenReturn(Optional.of(new TestCredential(
                "synthetic-saved-gemini-key".toCharArray()
            )));
        when(researchRepository.findCachedEquityThesis(any()))
            .thenReturn(Optional.of(new CachedEquityThesis(
                objectMapper.readTree(VALID_EQUITY_RESPONSE),
                Instant.now().getEpochSecond()
            )));

        var result = equityService.equityThesisBatch(
            localOwner,
            new EquityThesisBatchRequest(
                List.of("NSE_EQ|ABC"),
                List.of("NSE_EQ|ABC"),
                CONFIGURATION_ID,
                "GEMINI",
                "gemini-3.8-flash"
            )
        );

        assertThat(result.results()).hasSize(1);
        assertThat(result.results().getFirst().cacheSource()).isEqualTo("CACHE");
        verify(gemini, never()).generateEquityThesis(any(), any(), any());
    }

    private void stubPublishedRow(PublishedEquityScannerRow row) {
        stubPublishedRows(row);
    }

    private List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private void stubPublishedRows(PublishedEquityScannerRow... rows) {
        List<PublishedEquityScannerRow> rowsList = List.of(rows);
        when(researchRepository.findPublishedEquityScannerCatalog()).thenReturn(
            new PublishedEquityScannerCatalog(
                "AVAILABLE",
                "batch-1",
                "2026-12-14T09:00:00+05:30",
                rowsList.size(),
                Map.of(),
                rowsList.stream()
                    .map(row -> new PublishedEquityScannerListing(
                        row.ticker(),
                        row.instrumentKey(),
                        row.exchange(),
                        row.sector(),
                        row.isFno()
                    ))
                    .toList(),
                null
            )
        );
        when(researchRepository.findPublishedEquityScannerRows(anyList())).thenReturn(
            new PublishedEquityScannerRows("AVAILABLE", "batch-1", rowsList, null)
        );
    }

    private PublishedEquityScannerRow scannerRow(
        boolean stage2Passed,
        boolean locked,
        Instant quoteTimestamp
    ) {
        return scannerRow("ABC", stage2Passed, locked, quoteTimestamp);
    }

    private PublishedEquityScannerRow scannerRow(
        String symbol,
        boolean stage2Passed,
        boolean locked,
        Instant quoteTimestamp
    ) {
        return scannerRow(symbol, stage2Passed, stage2Passed, locked, quoteTimestamp);
    }

    private PublishedEquityScannerRow scannerRow(
        String symbol,
        boolean stage2Passed,
        boolean decisionPassed,
        boolean locked,
        Instant quoteTimestamp
    ) {
        return scannerRow(
            symbol,
            stage2Passed,
            decisionPassed,
            locked,
            quoteTimestamp,
            true
        );
    }

    private PublishedEquityScannerRow scannerRow(
        String symbol,
        boolean stage2Passed,
        boolean decisionPassed,
        boolean locked,
        Instant quoteTimestamp,
        boolean hasTechnicalFeatures
    ) {
        return scannerRow(
            symbol,
            stage2Passed,
            decisionPassed,
            locked,
            quoteTimestamp,
            hasTechnicalFeatures,
            true
        );
    }

    private PublishedEquityScannerRow scannerRow(
        String symbol,
        boolean stage2Passed,
        boolean decisionPassed,
        boolean locked,
        Instant quoteTimestamp,
        boolean hasTechnicalFeatures,
        boolean hasEnrichmentTimestamp
    ) {
        String timestamp = quoteTimestamp.toString();
        Map<String, Object> technicalFeatures = hasTechnicalFeatures
            ? Map.of("rvol_20", 1.2, "rsi_14", 56.0, "adx_14", 25.0, "last_price", 100.0)
            : Map.of();
        Map<String, Object> enrichment = new LinkedHashMap<>();
        enrichment.put("fetched_at", hasEnrichmentTimestamp ? timestamp : null);
        enrichment.put("derivatives", Map.of("status", "UNAVAILABLE"));
        enrichment.put("news_and_consensus", Map.of("status", "UNAVAILABLE"));
        return new PublishedEquityScannerRow(
            symbol,
            "NSE_EQ|" + symbol,
            "NSE",
            "Industrials",
            true,
            100.0,
            1.25,
            2.5,
            7.5,
            1.2,
            56.0,
            15,
            15,
            "STRONG BUY",
            "SHORT + LONG",
            "A",
            7.0,
            "All Gates Passed",
            stage2Passed,
            locked,
            120,
            timestamp,
            Map.of("instrument_key", "NSE_EQ|" + symbol, "symbol", symbol),
            Map.of(
                "instrument_key", "NSE_EQ|" + symbol,
                "last_price", 100.0,
                "timestamp", timestamp,
                "is_circuit_locked", locked
            ),
            technicalFeatures,
            Map.of("piotroski_f_score", 7, "altman_z_score", 3.2),
            Map.of(
                "passed", decisionPassed,
                "score", 15,
                "signal_tier", "STRONG_BUY"
            ),
            enrichment,
            Map.of("^NSEI", Map.of("close", 24_000.0)),
            timestamp
        );
    }

    private static final String CONFIGURATION_ID =
        "00000000-0000-4000-8000-000000000001";

    private static final class TestCredential implements AiCredentialProvider.AiCredential {
        private final char[] value;
        private boolean closed;

        private TestCredential(char[] value) {
            this.value = value.clone();
        }

        @Override
        public char[] value() {
            return value.clone();
        }

        @Override
        public void close() {
            java.util.Arrays.fill(value, '\0');
            closed = true;
        }
    }
}
