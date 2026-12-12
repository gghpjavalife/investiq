package com.investiq.mutualfunds.service;

import com.investiq.mutualfunds.dto.MutualFundHoldingRequest;
import com.investiq.mutualfunds.dto.MutualFundHoldingResponse;
import com.investiq.mutualfunds.dto.MutualFundValuationRequest;
import com.investiq.mutualfunds.dto.MutualFundValuationResponse;
import com.investiq.mutualfunds.exception.MutualFundValidationException;
import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.shared.financial.FinancialPrecision;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class MutualFundValuationService {
    private static final int SCALE = FinancialPrecision.FINANCIAL_SCALE;
    private static final RoundingMode ROUNDING = FinancialPrecision.FINANCIAL_ROUNDING;
    private static final String INVALID_VALUES =
        "The CSV contains invalid units, cost NAV, or latest NAV.";
    private static final String REQUIRED_FIELDS =
        "Mutual-fund data must include Fund, Units, Avg_NAV, and Latest_NAV columns.";
    private final PortfolioCalculationService portfolioCalculationService;

    public MutualFundValuationService(
        PortfolioCalculationService portfolioCalculationService
    ) {
        this.portfolioCalculationService = portfolioCalculationService;
    }

    public MutualFundValuationResponse value(MutualFundValuationRequest request) {
        if (request == null || request.holdings() == null) {
            throw new MutualFundValidationException(REQUIRED_FIELDS);
        }
        List<MutualFundHoldingRequest> source = request.holdings();
        List<MutualFundHoldingRequest> normalized = new ArrayList<>(source.size());
        List<HoldingInput> calculationInputs = new ArrayList<>(source.size());

        for (MutualFundHoldingRequest holding : source) {
            if (holding == null
                || holding.fund() == null
                || holding.fund().strip().isEmpty()) {
                throw new MutualFundValidationException(
                    "Every mutual-fund row must include a fund name."
                );
            }
            if (!isValidValue(holding.units(), true)
                || !isValidValue(holding.averageNav(), true)
                || !isValidValue(holding.latestNav(), false)) {
                throw new MutualFundValidationException(INVALID_VALUES);
            }

            MutualFundHoldingRequest row = new MutualFundHoldingRequest(
                holding.fund().strip(),
                optionalText(holding.folio()),
                optionalText(holding.isin()),
                holding.units(),
                holding.averageNav(),
                holding.latestNav(),
                optionalText(holding.navDate())
            );
            normalized.add(row);
            calculationInputs.add(new HoldingInput(
                row.fund(),
                "Mutual fund",
                row.units(),
                row.averageNav(),
                row.latestNav()
            ));
        }

        var summary = portfolioCalculationService.calculate(calculationInputs);
        List<MutualFundHoldingResponse> holdings = new ArrayList<>(normalized.size());
        for (int index = 0; index < normalized.size(); index++) {
            MutualFundHoldingRequest sourceRow = normalized.get(index);
            var calculated = summary.holdings().get(index);
            holdings.add(new MutualFundHoldingResponse(
                sourceRow.fund(),
                sourceRow.folio(),
                sourceRow.isin(),
                sourceRow.units(),
                sourceRow.averageNav(),
                sourceRow.latestNav(),
                sourceRow.navDate(),
                sourceRow.units()
                    .multiply(sourceRow.averageNav())
                    .setScale(SCALE, ROUNDING),
                calculated.marketValue(),
                calculated.profitLoss(),
                percentage(
                    calculated.profitLoss(),
                    sourceRow.units().multiply(sourceRow.averageNav())
                )
            ));
        }

        return new MutualFundValuationResponse(
            summary.investedValue(),
            summary.grossExposure(),
            summary.profitLoss(),
            percentage(summary.profitLoss(), summary.investedValue()),
            holdings
        );
    }

    private boolean isValidValue(BigDecimal value, boolean mayBeZero) {
        return value != null
            && (mayBeZero ? value.signum() >= 0 : value.signum() > 0);
    }

    private String optionalText(String value) {
        return value == null ? "" : value;
    }

    private BigDecimal percentage(BigDecimal profitLoss, BigDecimal investedValue) {
        if (investedValue.signum() == 0) {
            return BigDecimal.ZERO.setScale(SCALE);
        }
        return profitLoss
            .multiply(BigDecimal.valueOf(100))
            .divide(investedValue, SCALE, ROUNDING);
    }
}
