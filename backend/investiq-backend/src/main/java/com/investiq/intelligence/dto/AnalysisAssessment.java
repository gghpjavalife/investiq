package com.investiq.intelligence.dto;

import java.util.List;

public record AnalysisAssessment(
    String sentiment,
    String summary,
    List<String> strengths,
    List<String> warnings,
    List<String> suggestions
) {
}
