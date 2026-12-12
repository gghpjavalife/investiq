package com.investiq.risk.model;

import java.util.List;

public record RiskAssessment(
    boolean approved,
    String guardrailStatus,
    List<ApprovedTrade> approvedTrades,
    List<String> auditTrail,
    List<String> warnings
) {
}
