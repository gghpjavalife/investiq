package com.investiq.risk.dto;

import java.util.List;

public record RiskAssessmentResponse(
    boolean approved,
    String guardrailStatus,
    List<RiskApprovedTradeResponse> approvedTrades,
    List<String> auditTrail,
    List<String> warnings
) {
}
