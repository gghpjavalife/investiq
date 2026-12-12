package com.investiq.intelligence.controller;

import com.investiq.intelligence.dto.AiAnalysisRequest;
import com.investiq.intelligence.dto.IntelligenceResponse;
import com.investiq.intelligence.service.IntelligenceAnalysisService;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/intelligence")
public class IntelligenceController {
    private final IntelligenceAnalysisService analysisService;

    public IntelligenceController(IntelligenceAnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    @PostMapping("/analyze")
    public ApiResponse<IntelligenceResponse> analyze(
        @Valid @RequestBody AiAnalysisRequest request
    ) {
        return ApiResponse.success(analysisService.analyze(request));
    }
}
