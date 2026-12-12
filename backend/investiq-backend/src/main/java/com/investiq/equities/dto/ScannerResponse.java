package com.investiq.equities.dto;

import com.investiq.equities.model.ScannerResult;
import java.util.List;

public record ScannerResponse(List<ScannerResult> results) {
}
