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

    private String fixture(String path) throws IOException {
        try (var input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
