package com.investiq.trading.service;

import com.investiq.risk.service.RiskAssessmentService;
import com.investiq.trading.model.TradeResearch;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class TradingResearchService {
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
                .divide(entryPrice.subtract(stopLoss), 8, RoundingMode.HALF_UP);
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
            return perAddBudget.divide(
                price,
                0,
                RoundingMode.DOWN
            ).intValue();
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
        try {
            quantity.toBigIntegerExact();
        } catch (ArithmeticException exception) {
            return false;
        }
        double held = holdingQuantity == null
            ? 0.0
            : holdingQuantity.doubleValue();
        double value = quantity.doubleValue();
        if (!Double.isFinite(value)
            || Math.rint(value) != value
            || Math.abs(value) > 9007199254740991L) {
            return false;
        }
        return held <= 0 || value >= -Math.floor(held);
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
