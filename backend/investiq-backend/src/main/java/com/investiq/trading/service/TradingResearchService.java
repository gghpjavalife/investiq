package com.investiq.trading.service;

import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.shared.financial.FinancialPrecision;
import com.investiq.trading.model.TradeResearch;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class TradingResearchService {
    private static final BigInteger MAX_SAFE_QUANTITY =
        BigInteger.valueOf(9_007_199_254_740_991L);
    private final RiskAssessmentService riskService;

    public TradingResearchService(RiskAssessmentService riskService) {
        this.riskService = riskService;
    }

    public TradeResearch research(
        String ticker,
        BigDecimal currentPrice,
        BigDecimal entryPrice,
        BigDecimal targetPrice,
        BigDecimal stopLoss,
        BigDecimal suppliedRiskReward,
        BigDecimal confidenceScore,
        String holdingPeriod,
        BigDecimal allocatableCash
    ) {
        boolean valid = ticker != null
            && !ticker.isBlank()
            && isPositive(entryPrice)
            && isPositive(targetPrice)
            && isPositive(stopLoss)
            && entryPrice.compareTo(stopLoss) > 0
            && targetPrice.compareTo(entryPrice) > 0
            && isFinitePositive(suppliedRiskReward)
            && isValidConfidence(confidenceScore)
            && holdingPeriod != null
            && !holdingPeriod.isBlank();

        BigDecimal riskReward = BigDecimal.ZERO;
        if (valid) {
            riskReward = targetPrice.subtract(entryPrice)
                .divide(
                    entryPrice.subtract(stopLoss),
                    FinancialPrecision.FINANCIAL_SCALE,
                    FinancialPrecision.FINANCIAL_ROUNDING
                );
        }
        int quantity = valid
            ? riskService.calculateWholeShareQuantity(
                allocatableCash,
                entryPrice
            )
            : 0;

        return new TradeResearch(
            ticker.trim().toUpperCase(Locale.ROOT),
            currentPrice,
            entryPrice,
            targetPrice,
            stopLoss,
            riskReward,
            confidenceScore,
            holdingPeriod,
            quantity,
            valid
        );
    }

    public int rebalanceQuantity(
        String action,
        Integer holdingQuantity,
        BigDecimal price,
        BigDecimal perAddBudget
    ) {
        int held = holdingQuantity == null ? 0 : Math.max(holdingQuantity, 0);
        if ("ADD".equalsIgnoreCase(action)) {
            if (price == null
                || price.signum() <= 0
                || perAddBudget == null) {
                return 0;
            }
            return riskService.calculateWholeShareQuantity(perAddBudget, price);
        }
        if (held == 0) {
            return 0;
        }
        int trim = Math.max(1, held / 4);
        return -Math.min(trim, held);
    }

    public boolean validateQuantity(
        BigDecimal holdingQuantity,
        BigDecimal quantity
    ) {
        if (quantity == null) {
            return false;
        }
        BigInteger wholeQuantity;
        try {
            wholeQuantity = quantity.toBigIntegerExact();
        } catch (ArithmeticException exception) {
            return false;
        }
        if (wholeQuantity.abs().compareTo(MAX_SAFE_QUANTITY) > 0) {
            return false;
        }
        BigDecimal held = holdingQuantity == null
            ? BigDecimal.ZERO
            : holdingQuantity;
        if (held.signum() <= 0) {
            return true;
        }
        BigDecimal minimumSell = held.setScale(0, RoundingMode.FLOOR).negate();
        return new BigDecimal(wholeQuantity).compareTo(minimumSell) >= 0;
    }

    private boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private boolean isFinitePositive(BigDecimal value) {
        return value != null
            && value.signum() > 0;
    }

    private boolean isValidConfidence(BigDecimal score) {
        return score != null
            && score.compareTo(BigDecimal.ZERO) >= 0
            && score.compareTo(new BigDecimal("100")) <= 0;
    }
}
