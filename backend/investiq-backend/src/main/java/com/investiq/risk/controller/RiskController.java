package com.investiq.risk.controller;

import com.investiq.risk.dto.RiskAssessmentRequest;
import com.investiq.risk.dto.RiskAssessmentResponse;
import com.investiq.risk.dto.RiskApprovedTradeResponse;
import com.investiq.risk.model.RiskAssessment;
import com.investiq.risk.model.RiskCandidate;
import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/risk")
public class RiskController {
    private final RiskAssessmentService riskService;

    public RiskController(RiskAssessmentService riskService) {
        this.riskService = riskService;
    }

    @PostMapping("/assess")
    public ApiResponse<RiskAssessmentResponse> assess(
        @Valid @RequestBody RiskAssessmentRequest request
    ) {
        List<RiskCandidate> candidates = request.candidates().stream()
            .map(candidate -> new RiskCandidate(
                candidate.ticker(),
                candidate.entryPrice(),
                candidate.targetPrice(),
                candidate.confidenceScore(),
                candidate.sector()
            ))
            .toList();
        RiskAssessment assessment = riskService.assess(
            request.now(),
            request.realizedDailyLossPct(),
            request.buyLockUntil(),
            request.activePositionsCount(),
            request.cashBalance(),
            request.maxAllocationPct(),
            request.enabledRules(),
            request.sectorHoldings(),
            candidates,
            request.allowedTickers()
        );
        List<RiskApprovedTradeResponse> trades = assessment.approvedTrades().stream()
            .map(trade -> new RiskApprovedTradeResponse(
                trade.ticker(),
                trade.entryPrice(),
                trade.targetPrice(),
                trade.confidenceScore(),
                trade.sector(),
                trade.quantity()
            ))
            .toList();
        return ApiResponse.success(new RiskAssessmentResponse(
            assessment.approved(),
            assessment.guardrailStatus(),
            trades,
            assessment.auditTrail(),
            assessment.warnings()
        ));
    }
}
