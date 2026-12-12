package com.investiq.mutualfunds.controller;

import com.investiq.mutualfunds.dto.MutualFundValuationRequest;
import com.investiq.mutualfunds.dto.MutualFundValuationResponse;
import com.investiq.mutualfunds.service.MutualFundValuationService;
import com.investiq.shared.dto.ApiResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/mutual-funds")
public class MutualFundController {
    private final MutualFundValuationService valuationService;

    public MutualFundController(MutualFundValuationService valuationService) {
        this.valuationService = valuationService;
    }

    @PostMapping("/valuation")
    public ApiResponse<MutualFundValuationResponse> value(
        @RequestBody(required = false) MutualFundValuationRequest request
    ) {
        return ApiResponse.success(valuationService.value(request));
    }
}
