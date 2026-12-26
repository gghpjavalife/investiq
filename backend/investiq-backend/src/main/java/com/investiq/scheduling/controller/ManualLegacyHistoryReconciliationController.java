package com.investiq.scheduling.controller;

import com.investiq.scheduling.model.LegacyHistoryReconciliationConfirmationRequest;
import com.investiq.scheduling.model.LegacyHistoryReconciliationExecutionResponse;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightRequest;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightResponse;
import com.investiq.scheduling.service.ManualLegacyHistoryReconciliationService;
import com.investiq.scheduling.service.ManualPipelineExecutionService;
import com.investiq.shared.dto.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@ConditionalOnExpression(
    "!${investiq.scheduling.enabled:false} "
        + "&& ${investiq.scheduling.manual.enabled:false}"
)
@RequestMapping("/api/v1/scheduling/manual-history-reconciliation")
public class ManualLegacyHistoryReconciliationController {
    private final ManualLegacyHistoryReconciliationService reconciliationService;

    public ManualLegacyHistoryReconciliationController(
        ManualLegacyHistoryReconciliationService reconciliationService
    ) {
        this.reconciliationService = reconciliationService;
    }

    @PostMapping("/preflight")
    public ApiResponse<LegacyHistoryReconciliationPreflightResponse> preflight(
        @RequestHeader(
            name = ManualPipelineExecutionService.OPERATOR_HEADER,
            required = false
        ) String operatorToken,
        @RequestBody LegacyHistoryReconciliationPreflightRequest request
    ) {
        return ApiResponse.success(
            reconciliationService.preflight(
                request == null ? null : request.runId(),
                operatorToken
            )
        );
    }

    @PostMapping("/confirm")
    public ApiResponse<LegacyHistoryReconciliationExecutionResponse> confirm(
        @RequestHeader(
            name = ManualPipelineExecutionService.OPERATOR_HEADER,
            required = false
        ) String operatorToken,
        @RequestBody LegacyHistoryReconciliationConfirmationRequest request
    ) {
        return ApiResponse.success(reconciliationService.confirm(request, operatorToken));
    }
}
