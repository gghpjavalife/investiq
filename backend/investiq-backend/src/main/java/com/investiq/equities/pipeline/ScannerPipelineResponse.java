package com.investiq.equities.pipeline;

import com.investiq.equities.model.ScannerResult;
import java.util.List;

public record ScannerPipelineResponse(
    List<ScannerStageResult> stages,
    List<ScannerResult> rankedResults
) {
}
