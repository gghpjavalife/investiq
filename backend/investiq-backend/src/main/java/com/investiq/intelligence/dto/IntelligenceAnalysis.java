package com.investiq.intelligence.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record IntelligenceAnalysis(
    String analysis,
    AnalysisAssessment assessment,
    @JsonProperty("cash_deployment_list") List<TradeTarget> cashDeploymentList
) {
}
