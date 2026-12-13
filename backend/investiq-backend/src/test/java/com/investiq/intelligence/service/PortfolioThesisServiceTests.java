package com.investiq.intelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.intelligence.dto.PortfolioThesisRequest;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.util.Optional;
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
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IntelligenceAnalysisService service = new IntelligenceAnalysisService(
        analysisProvider,
        new AiResponseNormalizer(objectMapper, new RiskAssessmentService()),
        credentials,
        gemini
    );
    private final VerifiedOwnerScope localOwner = new AuthenticatedOwnerResolver("local")
        .resolveScope(new PreAuthenticatedAuthenticationToken(
            "local-user", "", AuthorityUtils.NO_AUTHORITIES
        ));
    private JsonNode payload;

    @BeforeEach
    void setUp() throws Exception {
        payload = objectMapper.readTree("""
            {"holdings":[{"symbol":"ABC"}],"portfolio_metrics":{}}
            """);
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
