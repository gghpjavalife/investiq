package com.investiq.trading.controller;

import com.investiq.shared.dto.ApiResponse;
import com.investiq.trading.dto.QuantityValidationRequest;
import com.investiq.trading.dto.QuantityValidationResponse;
import com.investiq.trading.dto.RebalanceRequest;
import com.investiq.trading.dto.RebalanceResponse;
import com.investiq.trading.dto.TradeResearchRequest;
import com.investiq.trading.dto.TradeResearchResponse;
import com.investiq.trading.model.TradeResearch;
import com.investiq.trading.service.TradingResearchService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/trading")
public class TradingController {
    private final TradingResearchService tradingService;

    public TradingController(TradingResearchService tradingService) {
        this.tradingService = tradingService;
    }

    @PostMapping("/research")
    public ApiResponse<TradeResearchResponse> research(
        @Valid @RequestBody TradeResearchRequest request
    ) {
        TradeResearch research = tradingService.research(
            request.ticker(),
            request.currentPrice(),
            request.entryPrice(),
            request.targetPrice(),
            request.stopLoss(),
            request.suppliedRiskRewardRatio(),
            request.confidenceScore(),
            request.holdingPeriod(),
            request.allocatableCash()
        );
        return ApiResponse.success(new TradeResearchResponse(
            research.ticker(),
            research.currentPrice(),
            research.entryPrice(),
            research.targetPrice(),
            research.stopLoss(),
            research.riskRewardRatio(),
            research.confidenceScore(),
            research.holdingPeriod(),
            research.quantity(),
            research.valid()
        ));
    }

    @PostMapping("/rebalance")
    public ApiResponse<RebalanceResponse> rebalance(
        @Valid @RequestBody RebalanceRequest request
    ) {
        int quantity = tradingService.rebalanceQuantity(
            request.action(),
            request.holdingQuantity(),
            request.price(),
            request.perAddBudget()
        );
        return ApiResponse.success(new RebalanceResponse(quantity));
    }

    @PostMapping("/quantity-validation")
    public ApiResponse<QuantityValidationResponse> validateQuantity(
        @Valid @RequestBody QuantityValidationRequest request
    ) {
        boolean valid = tradingService.validateQuantity(
            request.holdingQuantity(),
            request.quantity()
        );
        return ApiResponse.success(new QuantityValidationResponse(valid));
    }
}
