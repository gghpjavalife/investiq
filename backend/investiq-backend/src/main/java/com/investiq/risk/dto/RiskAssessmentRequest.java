package com.investiq.risk.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

public record RiskAssessmentRequest(
    ZonedDateTime now,
    BigDecimal realizedDailyLossPct,
    ZonedDateTime buyLockUntil,
    Integer activePositionsCount,
    BigDecimal cashBalance,
    BigDecimal maxAllocationPct,
    Set<Integer> enabledRules,
    List<String> sectorHoldings,
    @NotNull List<@Valid RiskCandidateRequest> candidates,
    Set<String> allowedTickers
) {
}
