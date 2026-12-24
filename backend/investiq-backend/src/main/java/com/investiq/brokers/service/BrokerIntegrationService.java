package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerMutualFundHolding;
import com.investiq.brokers.model.BrokerSyncResponse;
import com.investiq.brokers.model.BrokerSyncFeed;
import com.investiq.brokers.model.BrokerSyncFeedDiagnostic;
import com.investiq.brokers.model.BrokerSyncFeedStatus;
import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.repository.TursoResearchRepository;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class BrokerIntegrationService {
    private final BrokerReadOnlyClient readOnlyClient;
    private final BrokerAdapterRegistry adapters;
    private final PortfolioCalculationService portfolioCalculations;
    private final TursoResearchRepository tursoResearch;
    private final BrokerMutualFundValuationService mutualFundValuation;

    @Autowired
    public BrokerIntegrationService(
        BrokerReadOnlyClient readOnlyClient,
        BrokerAdapterRegistry adapters,
        PortfolioCalculationService portfolioCalculations,
        TursoResearchRepository tursoResearch,
        BrokerMutualFundValuationService mutualFundValuation
    ) {
        this.readOnlyClient = readOnlyClient;
        this.adapters = adapters;
        this.portfolioCalculations = portfolioCalculations;
        this.tursoResearch = tursoResearch;
        this.mutualFundValuation = mutualFundValuation;
    }

    public BrokerIntegrationService(
        BrokerReadOnlyClient readOnlyClient,
        BrokerAdapterRegistry adapters,
        PortfolioCalculationService portfolioCalculations,
        TursoResearchRepository tursoResearch
    ) {
        this(
            readOnlyClient,
            adapters,
            portfolioCalculations,
            tursoResearch,
            new BrokerMutualFundValuationService()
        );
    }

    public BrokerIntegrationService(
        BrokerReadOnlyClient readOnlyClient,
        BrokerAdapterRegistry adapters,
        PortfolioCalculationService portfolioCalculations
    ) {
        this(
            readOnlyClient,
            adapters,
            portfolioCalculations,
            symbols -> Map.of(),
            new BrokerMutualFundValuationService()
        );
    }

    public BrokerSyncResponse sync(VerifiedOwnerScope owner, BrokerId broker) {
        Instant attemptedAt = Instant.now();
        BrokerAdapter adapter = adapters.get(broker);
        var snapshot = readOnlyClient.fetch(owner, broker);
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        diagnostics.putAll(snapshot.feedDiagnostics());
        var cash = normalizedCash(adapter, snapshot, diagnostics);
        var holdingInputs = normalizedFeed(
            snapshot.holdings(),
            BrokerSyncFeed.EQUITY,
            diagnostics,
            () -> adapter.holdings(snapshot.holdings())
        );
        var positionInputs = normalizedFeed(
            snapshot.positions(),
            BrokerSyncFeed.TRADING,
            diagnostics,
            () -> adapter.positions(snapshot.positions())
        );
        List<BrokerMutualFundHolding> mutualFundHoldings = mutualFundValuation.value(
            normalizedFeed(
                snapshot.mutualFunds(),
                BrokerSyncFeed.MUTUAL_FUNDS,
                diagnostics,
                () -> adapter.mutualFundHoldings(snapshot.mutualFunds())
            )
        );
        List<HoldingInput> mutualFundInputs = mutualFundCalculationInputs(mutualFundHoldings);
        List<HoldingInput> enrichedHoldings = enrichHoldings(holdingInputs);
        PortfolioSummary holdings = portfolioCalculations.calculate(enrichedHoldings);
        PortfolioSummary positions = portfolioCalculations.calculate(positionInputs);
        var combinedInputs = new ArrayList<HoldingInput>(enrichedHoldings);
        combinedInputs.addAll(positionInputs.stream()
            .map(input -> new HoldingInput(
                input.symbol(),
                "Trading",
                input.quantity(),
                input.averageCost(),
                input.marketPrice(),
                input.exchange()
            ))
            .toList());
        combinedInputs.addAll(mutualFundInputs);
        PortfolioSummary mutualFunds = portfolioCalculations.calculate(mutualFundInputs);
        PortfolioSummary portfolio = portfolioCalculations.calculate(combinedInputs);
        mutualFundHoldings = mutualFundValuation.allocate(
            mutualFundHoldings,
            portfolio.grossExposure()
        );
        Instant fetchedAt = snapshot.fetchedAt() == null ? Instant.now() : snapshot.fetchedAt();
        boolean anySuccess = hasSuccessfulFeed(diagnostics);
        Instant lastSuccessfulAt = anySuccess ? fetchedAt : null;
        return new BrokerSyncResponse(
            broker,
            cash,
            holdings,
            positions,
            portfolio,
            lastSuccessfulAt == null ? fetchedAt : lastSuccessfulAt,
            mutualFunds,
            snapshot.accountIdentity(),
            attemptedAt,
            lastSuccessfulAt,
            nextAutoRefreshAt(attemptedAt, diagnostics),
            diagnostics,
            mutualFundHoldings
        );
    }

    public void clearAccountIdentity(VerifiedOwnerScope owner, BrokerId broker) {
        readOnlyClient.clearAccountIdentity(owner, broker);
    }

    private List<HoldingInput> enrichHoldings(List<HoldingInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        Map<String, HoldingResearchEnrichment> research = tursoResearch.findForResearchIdentities(
            inputs.stream()
                .map(input -> new HoldingResearchIdentity(
                    input.symbol(),
                    input.exchange(),
                    null
                ))
                .toList()
        );
        return inputs.stream()
            .map(input -> new HoldingInput(
                input.symbol(),
                input.assetType(),
                input.quantity(),
                input.averageCost(),
                input.marketPrice(),
                input.exchange(),
                research.getOrDefault(
                    input.symbol().toUpperCase(java.util.Locale.ROOT),
                    HoldingResearchEnrichment.noRecord()
                )
            ))
            .toList();
    }

    private java.math.BigDecimal normalizedCash(
        BrokerAdapter adapter,
        com.investiq.brokers.model.BrokerReadOnlySnapshot snapshot,
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics
    ) {
        if (isUnavailable(snapshot.account(), BrokerSyncFeed.CASH, diagnostics)) {
            return null;
        }
        try {
            var cash = adapter.availableCash(snapshot.account()).orElse(null);
            if (cash == null) {
                markUnavailable(diagnostics, BrokerSyncFeed.CASH,
                    "Broker did not return an available cash value.");
            }
            return cash;
        } catch (BrokerDataException exception) {
            markNormalizationError(diagnostics, BrokerSyncFeed.CASH, exception);
            return null;
        }
    }

    private <T> List<T> normalizedFeed(
        Object payload,
        BrokerSyncFeed feed,
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        java.util.function.Supplier<List<T>> normalizer
    ) {
        if (isUnavailable(payload, feed, diagnostics)) {
            return List.of();
        }
        try {
            return normalizer.get();
        } catch (BrokerDataException exception) {
            markNormalizationError(diagnostics, feed, exception);
            return List.of();
        }
    }

    private List<HoldingInput> mutualFundCalculationInputs(
        List<BrokerMutualFundHolding> holdings
    ) {
        return holdings.stream()
            .filter(holding -> holding.quantity() != null
                && holding.averagePrice() != null
                && holding.lastPrice() != null)
            .map(holding -> new HoldingInput(
                holding.fund() == null || holding.fund().isBlank()
                    ? holding.instrumentKey()
                    : holding.fund(),
                "Mutual fund",
                holding.quantity(),
                holding.averagePrice(),
                holding.lastPrice()
            ))
            .filter(input -> input.symbol() != null && !input.symbol().isBlank())
            .toList();
    }

    private boolean isUnavailable(
        Object payload,
        BrokerSyncFeed feed,
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics
    ) {
        BrokerSyncFeedDiagnostic diagnostic = diagnostics.get(feed);
        if (diagnostic != null
            && diagnostic.status() != BrokerSyncFeedStatus.SUCCESS) {
            return true;
        }
        if (payload == null) {
            markUnavailable(diagnostics, feed, "Broker did not return this data feed.");
            return true;
        }
        if (diagnostic == null) {
            markSuccess(diagnostics, feed);
        }
        return false;
    }

    private void markNormalizationError(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed,
        BrokerDataException exception
    ) {
        Instant now = Instant.now();
        diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
            BrokerSyncFeedStatus.ERROR,
            exception.getMessage(),
            now,
            now,
            exception.httpStatus(),
            null,
            null
        ));
    }

    private void markUnavailable(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed,
        String message
    ) {
        Instant now = Instant.now();
        BrokerSyncFeedDiagnostic existing = diagnostics.get(feed);
        if (existing == null || existing.status() == BrokerSyncFeedStatus.SUCCESS) {
            diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
                BrokerSyncFeedStatus.UNAVAILABLE,
                message,
                now,
                now,
                null,
                null,
                null
            ));
        }
    }

    private void markSuccess(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics,
        BrokerSyncFeed feed
    ) {
        Instant now = Instant.now();
        diagnostics.put(feed, new BrokerSyncFeedDiagnostic(
            BrokerSyncFeedStatus.SUCCESS,
            "Feed refreshed.",
            now,
            now,
            null,
            null,
            now
        ));
    }

    private boolean hasSuccessfulFeed(
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics
    ) {
        return diagnostics.entrySet().stream()
            .filter(entry -> entry.getKey() != BrokerSyncFeed.ACCOUNT_PROFILE)
            .anyMatch(entry -> entry.getValue().status() == BrokerSyncFeedStatus.SUCCESS);
    }

    private Instant nextAutoRefreshAt(
        Instant attemptedAt,
        Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> diagnostics
    ) {
        Instant next = attemptedAt.plusSeconds(60);
        boolean rateLimited = diagnostics.values().stream()
            .anyMatch(diagnostic -> Integer.valueOf(423).equals(diagnostic.httpStatus()));
        if (!rateLimited) {
            return next;
        }
        Instant backoff = attemptedAt.plusSeconds(600);
        return endOfSettlementWindow(attemptedAt)
            .filter(end -> end.isAfter(backoff))
            .orElse(backoff);
    }

    private java.util.Optional<Instant> endOfSettlementWindow(Instant now) {
        ZoneId zone = ZoneId.of("Asia/Kolkata");
        var local = now.atZone(zone);
        LocalTime time = local.toLocalTime();
        if (time.isBefore(LocalTime.of(1, 30))) {
            return java.util.Optional.of(local.toLocalDate()
                .atTime(1, 30)
                .atZone(zone)
                .toInstant());
        }
        if (!time.isBefore(LocalTime.of(23, 55))) {
            return java.util.Optional.of(local.toLocalDate().plusDays(1)
                .atTime(1, 30)
                .atZone(zone)
                .toInstant());
        }
        return java.util.Optional.empty();
    }
}
