package com.investiq.equities.pipeline;

import java.util.List;

public record ScannerStageResult(
    int stage,
    String name,
    ScannerStageStatus status,
    int itemCount,
    List<String> messages
) {
}
