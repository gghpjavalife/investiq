package com.investiq.portfolio.service;

import com.investiq.portfolio.model.CalculatedHolding;
import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.NormalizedHolding;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.shared.financial.FinancialPrecision;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class PortfolioCalculationService {
    private static final RoundingMode ROUNDING = FinancialPrecision.FINANCIAL_ROUNDING;
    private static final int SCALE = FinancialPrecision.FINANCIAL_SCALE;

    public PortfolioSummary calculate(List<HoldingInput> inputs) {
        List<NormalizedHolding> normalized = inputs == null
            ? List.of()
            : inputs.stream()
                .filter(input -> input != null && input.symbol() != null)
                .filter(input -> !input.symbol().isBlank())
                .map(this::normalize)
                .toList();

        List<CalculatedHolding> holdings = normalized.stream()
            .map(this::calculateHolding)
            .toList();

        BigDecimal gross = holdings.stream()
            .map(CalculatedHolding::marketValue)
            .map(BigDecimal::abs)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal net = holdings.stream()
            .map(CalculatedHolding::marketValue)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pnl = holdings.stream()
            .map(CalculatedHolding::profitLoss)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal costBasis = normalized.stream()
            .map(holding -> holding.quantity().multiply(holding.averageCost()).abs())
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal netExposure = money(net);
        BigDecimal grossExposure = money(gross);
        BigDecimal totalPnl = money(pnl);
        BigDecimal returnPct = costBasis.signum() == 0
            ? BigDecimal.ZERO.setScale(SCALE)
            : percentage(totalPnl, costBasis);

        List<CalculatedHolding> allocated = holdings.stream()
            .map(holding -> holding.withAllocation(
                grossExposure.signum() == 0
                    ? BigDecimal.ZERO.setScale(SCALE)
                    : percentage(holding.marketValue().abs(), grossExposure)
            ))
            .toList();

        return new PortfolioSummary(
            grossExposure,
            netExposure,
            money(costBasis),
            totalPnl,
            returnPct,
            allocated
        );
    }

    private NormalizedHolding normalize(HoldingInput input) {
        return new NormalizedHolding(
            input.symbol().trim().toUpperCase(Locale.ROOT),
            normalizeAssetType(input.assetType()),
            valueOrZero(input.quantity()),
            valueOrZero(input.averageCost()),
            valueOrZero(input.marketPrice()),
            input.exchange(),
            input.enrichment()
        );
    }

    private CalculatedHolding calculateHolding(NormalizedHolding holding) {
        BigDecimal marketValue = money(
            holding.quantity().abs().multiply(holding.marketPrice())
        );
        BigDecimal pnl = "Mutual fund".equals(holding.assetType())
            ? money(
                holding.quantity().abs().multiply(
                    holding.marketPrice().subtract(holding.averageCost())
                )
            )
            : money(
                holding.quantity().multiply(
                    holding.marketPrice().subtract(holding.averageCost())
                )
            );
        BigDecimal costBasis = holding.quantity().multiply(holding.averageCost()).abs();
        BigDecimal returnPct = costBasis.signum() == 0
            ? BigDecimal.ZERO.setScale(SCALE)
            : percentage(pnl, costBasis);
        return new CalculatedHolding(
            holding.symbol(),
            holding.assetType(),
            scale(holding.quantity()),
            scale(holding.averageCost()),
            scale(holding.marketPrice()),
            marketValue,
            pnl,
            returnPct,
            BigDecimal.ZERO.setScale(SCALE),
            holding.exchange(),
            holding.enrichment() == null
                ? HoldingResearchEnrichment.unavailable()
                : holding.enrichment()
        );
    }

    private BigDecimal valueOrZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private String normalizeAssetType(String assetType) {
        if (assetType == null || assetType.isBlank()) {
            return "Equity";
        }
        if ("Equity".equalsIgnoreCase(assetType)) {
            return "Equity";
        }
        if ("Trading".equalsIgnoreCase(assetType)) {
            return "Trading";
        }
        if ("Mutual fund".equalsIgnoreCase(assetType)) {
            return "Mutual fund";
        }
        return "Equity";
    }

    private BigDecimal money(BigDecimal value) {
        return scale(value);
    }

    private BigDecimal scale(BigDecimal value) {
        return value.setScale(SCALE, ROUNDING);
    }

    private BigDecimal percentage(BigDecimal numerator, BigDecimal denominator) {
        return numerator
            .multiply(BigDecimal.valueOf(100))
            .divide(denominator, SCALE, ROUNDING);
    }
}
