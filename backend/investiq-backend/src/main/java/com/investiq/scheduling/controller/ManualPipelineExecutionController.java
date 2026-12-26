package com.investiq.scheduling.controller;

import com.investiq.scheduling.model.ManualPipelineExecutionRequest;
import com.investiq.scheduling.model.ManualPipelineExecutionResponse;
import com.investiq.scheduling.model.ManualHistoryBackfillDryRunResponse;
import com.investiq.scheduling.model.ManualHistoryBackfillExecutionResponse;
import com.investiq.scheduling.model.ManualHistoryBackfillRequest;
import com.investiq.scheduling.service.ManualPipelineExecutionService;
import com.investiq.shared.dto.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
@RequestMapping("/api/v1/scheduling")
public class ManualPipelineExecutionController {
    private final ManualPipelineExecutionService executionService;

    public ManualPipelineExecutionController(
        ManualPipelineExecutionService executionService
    ) {
        this.executionService = executionService;
    }

    @PostMapping("/manual-pipeline")
    public ApiResponse<ManualPipelineExecutionResponse> execute(
        @RequestHeader(
            name = ManualPipelineExecutionService.OPERATOR_HEADER,
            required = false
        ) String operatorToken,
        @RequestBody ManualPipelineExecutionRequest request
    ) {
        return ApiResponse.success(executionService.execute(request, operatorToken));
    }

    @PostMapping("/manual-history-backfill/dry-run")
    public ApiResponse<ManualHistoryBackfillDryRunResponse> dryRunHistoryBackfill(
        @RequestHeader(
            name = ManualPipelineExecutionService.OPERATOR_HEADER,
            required = false
        ) String operatorToken,
        @RequestBody ManualHistoryBackfillRequest request
    ) {
        return ApiResponse.success(
            executionService.dryRunHistoryBackfill(request, operatorToken)
        );
    }

    @PostMapping("/manual-history-backfill/execute")
    public ApiResponse<ManualHistoryBackfillExecutionResponse> executeHistoryBackfill(
        @RequestHeader(
            name = ManualPipelineExecutionService.OPERATOR_HEADER,
            required = false
        ) String operatorToken,
        @RequestBody ManualHistoryBackfillRequest request
    ) {
        return ApiResponse.success(
            executionService.executeHistoryBackfill(request, operatorToken)
        );
    }
}
