package com.investiq.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.intelligence.service.AiResponseNormalizer;
import com.investiq.risk.service.RiskAssessmentService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class AiResponseNormalizerTests {
    private final AiResponseNormalizer normalizer = new AiResponseNormalizer(
        new ObjectMapper(),
        new RiskAssessmentService()
    );

    @Test
    void pythonLegacyFixturePreservesDefaultsFilteringOrderingAndCalculatedRatio()
        throws IOException {
        var result = normalizer.normalize(
            fixture("intelligence/python-ai-response-fixture.json"),
            "Gemini",
            Map.of("RELIANCE", 110.0, "TCS", 105.0),
            Set.of("RELIANCE")
        );

        assertThat(result.rejectedTargetCount()).isEqualTo(2);
        assertThat(result.analysis().analysis()).isEqualTo(
            "review\n\n2 recommendation(s) were excluded because they were "
                + "duplicate or lacked a supported authenticated live quote."
        );
        assertThat(result.analysis().assessment().sentiment()).isEqualTo("cautious");
        assertThat(result.analysis().assessment().summary()).isEqualTo("review");
        assertThat(result.analysis().assessment().warnings()).containsExactly(
            "The provider did not return categorized assessment details."
        );
        assertThat(result.analysis().cashDeploymentList()).hasSize(1);
        var target = result.analysis().cashDeploymentList().getFirst();
        assertThat(target.ticker()).isEqualTo("RELIANCE");
        assertThat(target.currentPrice()).isEqualTo(110.0);
        assertThat(target.riskRewardRatio()).isEqualTo(2.0);
        assertThat(target.sector()).isEqualTo("Energy");
        assertThat(target.reasoning()).isEqualTo("Supported by supplied data");
    }

    @Test
    void pythonStructuredAssessmentFixtureDropsScenarios() throws IOException {
        var result = normalizer.normalize(
            fixture("intelligence/python-structured-assessment.json"),
            "Gemini",
            Map.of(),
            null
        );

        assertThat(result.analysis().assessment().sentiment()).isEqualTo("positive");
        assertThat(result.analysis().assessment().summary()).isEqualTo("Supported summary");
        assertThat(result.analysis().assessment().strengths())
            .containsExactly("Cash is available");
        assertThat(result.analysis().assessment().suggestions())
            .containsExactly("Review before acting");
        assertThat(result.analysis().cashDeploymentList()).isEmpty();
    }

    @Test
    void assessmentValidationErrorMatchesPythonProviderMessage() {
        assertThatThrownBy(() -> normalizer.normalize("""
            {"analysis":"review","assessment":{
              "sentiment":"unknown","summary":"Summary","strengths":[],
              "warnings":[],"suggestions":[]},"cash_deployment_list":[]}
            """, "Gemini", Map.of(), null))
            .isInstanceOf(AiResponseException.class)
            .hasMessage("Gemini returned an invalid assessment sentiment.");
    }

    @Test
    void malformedAndInvalidTargetsMatchPythonErrors() {
        assertThatThrownBy(() -> normalizer.normalize(
            "{\"analysis\":\"review\",\"cash_deployment_list\":[\"not-a-target\"]}",
            "Gemini",
            Map.of("RELIANCE", 110.0),
            null
        )).hasMessage("Gemini returned a malformed trade target.");

        assertThatThrownBy(() -> normalizer.normalize("""
            {"analysis":"review","cash_deployment_list":[{
              "Ticker":"RELIANCE","Entry_Price":100,"Target_Price":120,
              "Stop_Loss":90,"Risk_Reward_Ratio":2,"Confidence_Score":101,
              "Holding_Period":"2-6 weeks","Reasoning":"Reason",
              "Entry_Rationale":"Entry","Risk_Rationale":"Risk"}]}
            """, "Gemini", Map.of("RELIANCE", 110.0), null))
            .hasMessage("Gemini returned an unsupported or invalid trade target.");
    }

    @Test
    void parseErrorsMatchPythonProviderMessages() {
        assertThatThrownBy(() -> normalizer.normalize("", "Gemini", Map.of(), null))
            .hasMessage("Gemini returned an empty analysis response.");
        assertThatThrownBy(() -> normalizer.normalize("not-json", "Gemini", Map.of(), null))
            .hasMessage("Gemini returned invalid JSON.");
        assertThatThrownBy(() -> normalizer.normalize("[]", "Gemini", Map.of(), null))
            .hasMessage("Gemini returned an invalid portfolio analysis.");
        assertThatThrownBy(() -> normalizer.normalize(
            "{\"analysis\":\"review\"}", "Gemini", Map.of(), null
        )).hasMessage("Gemini response is missing the required JSON fields.");
    }

    @Test
    void confidenceAndQuoteFilteringHappenWithPythonBoundaryBehavior() {
        var accepted = normalizer.normalize("""
            {"analysis":"review","cash_deployment_list":[{
              "Ticker":" unknown ","Entry_Price":100,"Target_Price":120,
              "Stop_Loss":90,"Risk_Reward_Ratio":2,"Confidence_Score":0,
              "Holding_Period":"short","Reasoning":"Reason",
              "Entry_Rationale":"Entry","Risk_Rationale":"Risk"}]}
            """, "Gemini", Map.of("UNKNOWN", 50.0), null);
        assertThat(accepted.analysis().cashDeploymentList()).hasSize(1);
        assertThat(accepted.analysis().cashDeploymentList().getFirst().sector())
            .isEqualTo("Unclassified");

        var excluded = normalizer.normalize("""
            {"analysis":"review","cash_deployment_list":[{
              "Ticker":"UNKNOWN","Entry_Price":100,"Target_Price":120,
              "Stop_Loss":90,"Risk_Reward_Ratio":2,"Confidence_Score":101,
              "Holding_Period":"short","Reasoning":"Reason",
              "Entry_Rationale":"Entry","Risk_Rationale":"Risk"}]}
            """, "Gemini", Map.of(), null);
        assertThat(excluded.rejectedTargetCount()).isEqualTo(1);
    }

    @Test
    void portfolioThesisNormalizesEveryEquityActionAndOverridesAuthoritativeMetrics()
        throws IOException {
        var result = normalizer.normalizePortfolioThesis("""
            {
              "portfolio_health_summary":"Review supplied holdings only.",
              "top3_concentration_pct":91,
              "sector_exposure":[{"sector":"Generated","weight_pct":90}],
              "cash_deployment_guidance":"Retain cash until reviewed.",
              "action_plan":[
                {"symbol":"abc","action":"HOLD","confidence_pct":75,"rationale":"Supplied data only."}
              ]
            }
            """, new ObjectMapper().readTree("""
                {
                  "holdings":[{"symbol":"ABC"}],
                  "portfolio_metrics":{
                    "top3_concentration_pct":42.345,
                    "sector_exposure":[{"sector":"Unclassified","weight_pct":100}]
                  }
                }
                """));

        assertThat(result.path("top3_concentration_pct").doubleValue()).isEqualTo(42.34);
        assertThat(result.path("sector_exposure").get(0).path("sector").textValue())
            .isEqualTo("Unclassified");
        assertThat(result.path("action_plan").get(0).path("symbol").textValue())
            .isEqualTo("ABC");
        assertThat(result.path("action_plan").get(0).path("target_price").isNull()).isTrue();
    }

    @Test
    void portfolioThesisRejectsMissingOrDuplicateHoldingActions() throws IOException {
        String response = """
            {
              "portfolio_health_summary":"Review",
              "top3_concentration_pct":0,
              "sector_exposure":[],
              "cash_deployment_guidance":"Wait.",
              "action_plan":[
                {"symbol":"ABC","action":"HOLD","confidence_pct":75,"rationale":"Review."}
              ]
            }
            """;

        assertThatThrownBy(() -> normalizer.normalizePortfolioThesis(
            response,
            new ObjectMapper().readTree("""
                {"holdings":[{"symbol":"ABC"},{"symbol":"XYZ"}]}
                """)
        )).isInstanceOf(AiResponseException.class)
            .hasMessageContaining("did not cover each holding exactly once");
    }

    @Test
    void equityThesisClampsConfidenceAndRecomputesDirectionalRiskReward() throws IOException {
        var result = normalizer.normalizeEquityThesis("""
            {
              "symbol":"abc",
              "stance":"BUY",
              "confidence_score":0.92,
              "time_horizon":"POSITIONAL_2_6W",
              "entry_price":100,
              "stop_loss":95,
              "target_price":120,
              "risk_reward_ratio":99,
              "executive_thesis":"Grounded in the supplied snapshot.",
              "bull_catalysts":["Positive technical trend"],
              "bear_risks":["Fundamental coverage is limited"],
              "data_gap_warnings":["Provider warning"]
            }
            """, new ObjectMapper().readTree("""
                {
                  "symbol":"ABC",
                  "live_quote":{"last_price":100},
                  "missing_data_caveats":["MACRO_ANCHORS_UNAVAILABLE",
                    "FUNDAMENTALS_PENDING_OR_UNAVAILABLE"]
                }
                """));

        assertThat(result.path("confidence_score").doubleValue()).isEqualTo(0.65);
        assertThat(result.path("risk_reward_ratio").doubleValue()).isEqualTo(4.0);
        assertThat(result.path("symbol").textValue()).isEqualTo("ABC");
        var warnings = result.path("data_gap_warnings");
        assertThat(warnings).hasSize(3);
        assertThat(warnings.get(0).textValue()).isEqualTo("MACRO_ANCHORS_UNAVAILABLE");
        assertThat(warnings.get(1).textValue())
            .isEqualTo("FUNDAMENTALS_PENDING_OR_UNAVAILABLE");
        assertThat(warnings.get(2).textValue()).isEqualTo("Provider warning");
    }

    @Test
    void equityThesisRoundsBinaryFloatPricesLikePython() throws IOException {
        var result = normalizer.normalizeEquityThesis("""
            {
              "symbol":"ABC",
              "stance":"BUY",
              "confidence_score":0.8,
              "time_horizon":"SWING_1_5D",
              "entry_price":2.675,
              "stop_loss":2,
              "target_price":3,
              "executive_thesis":"Grounded in the supplied snapshot.",
              "bull_catalysts":[],
              "bear_risks":[],
              "data_gap_warnings":[]
            }
            """, new ObjectMapper().readTree("""
                {
                  "symbol":"ABC",
                  "live_quote":{"last_price":2.675},
                  "missing_data_caveats":[]
                }
                """));

        assertThat(result.path("entry_price").doubleValue()).isEqualTo(2.67);
    }

    @Test
    void equityThesisRejectsMissingConfidenceInsteadOfInventingZero() throws IOException {
        assertThatThrownBy(() -> normalizer.normalizeEquityThesis("""
            {
              "symbol":"ABC",
              "stance":"BUY",
              "confidence_score":null,
              "time_horizon":"SWING_1_5D",
              "executive_thesis":"Review the supplied snapshot.",
              "bull_catalysts":[],
              "bear_risks":[],
              "data_gap_warnings":[]
            }
            """, new ObjectMapper().readTree("""
                {"symbol":"ABC","live_quote":{"last_price":100},"missing_data_caveats":[]}
                """))).isInstanceOf(AiResponseException.class)
            .hasMessageContaining("invalid equity confidence score");
    }

    @Test
    void equityThesisRemovesInvalidPriceGeometryAndRejectsOtherSymbols() throws IOException {
        var payload = new ObjectMapper().readTree("""
            {"symbol":"ABC","live_quote":{"last_price":100},"missing_data_caveats":[]}
            """);
        var response = """
            {
              "symbol":"ABC",
              "stance":"BUY",
              "confidence_score":0.8,
              "time_horizon":"SWING_1_5D",
              "entry_price":100,
              "stop_loss":101,
              "target_price":99,
              "executive_thesis":"Review the supplied snapshot.",
              "bull_catalysts":[],
              "bear_risks":[],
              "data_gap_warnings":[]
            }
            """;

        var normalized = normalizer.normalizeEquityThesis(response, payload);
        assertThat(normalized.path("stop_loss").isNull()).isTrue();
        assertThat(normalized.path("target_price").isNull()).isTrue();
        var warnings = normalized.path("data_gap_warnings");
        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0).textValue())
            .isEqualTo("INVALID_BULLISH_STOP_LOSS_REMOVED");
        assertThat(warnings.get(1).textValue())
            .isEqualTo("INVALID_BULLISH_TARGET_REMOVED");
        assertThatThrownBy(() -> normalizer.normalizeEquityThesis(
            response.replace("\"symbol\":\"ABC\"", "\"symbol\":\"XYZ\""),
            payload
        )).isInstanceOf(AiResponseException.class)
            .hasMessageContaining("different stock symbol");
    }

    private String fixture(String path) throws IOException {
        try (var input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
