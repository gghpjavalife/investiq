package com.investiq.portfolio.controller;

import com.investiq.portfolio.dto.CalculatedHoldingResponse;
import com.investiq.portfolio.dto.PortfolioRequest;
import com.investiq.portfolio.dto.PortfolioResponse;
import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolio")
public class PortfolioController {
    private final PortfolioCalculationService calculationService;

    public PortfolioController(PortfolioCalculationService calculationService) {
        this.calculationService = calculationService;
    }

    @PostMapping("/calculate")
    public ApiResponse<PortfolioResponse> calculate(
        @Valid @RequestBody PortfolioRequest request
    ) {
        List<HoldingInput> inputs = request.holdings().stream()
            .map(holding -> new HoldingInput(
                holding.symbol(),
                holding.assetType(),
                holding.quantity(),
                holding.averageCost(),
                holding.marketPrice()
            ))
            .toList();
        PortfolioSummary summary = calculationService.calculate(inputs);
        List<CalculatedHoldingResponse> holdings = summary.holdings().stream()
            .map(holding -> new CalculatedHoldingResponse(
                holding.symbol(),
                holding.quantity(),
                holding.averageCost(),
                holding.marketPrice(),
                holding.marketValue(),
                holding.profitLoss(),
                holding.returnPercentage(),
                holding.allocationPercentage(),
                holding.enrichment().action(),
                holding.enrichment().dailyChangePercentage(),
                holding.enrichment().oneMonthChangePercentage(),
                holding.enrichment().threeMonthChangePercentage(),
                holding.enrichment().horizon(),
                holding.enrichment().positiveChecks(),
                holding.enrichment().gateReason(),
                holding.enrichment().aiReview(),
                holding.enrichment().fno(),
                holding.enrichment().instrumentKey()
            ))
            .toList();
        return ApiResponse.success(new PortfolioResponse(
            summary.grossExposure(),
            summary.netMarketValue(),
            summary.investedValue(),
            summary.profitLoss(),
            summary.returnPercentage(),
            holdings
        ));
    }
}
