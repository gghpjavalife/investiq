package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerSyncResponse;
import com.investiq.portfolio.model.HoldingInput;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.util.ArrayList;
import org.springframework.stereotype.Service;

@Service
public class BrokerIntegrationService {
    private final BrokerReadOnlyClient readOnlyClient;
    private final BrokerAdapterRegistry adapters;
    private final PortfolioCalculationService portfolioCalculations;

    public BrokerIntegrationService(
        BrokerReadOnlyClient readOnlyClient,
        BrokerAdapterRegistry adapters,
        PortfolioCalculationService portfolioCalculations
    ) {
        this.readOnlyClient = readOnlyClient;
        this.adapters = adapters;
        this.portfolioCalculations = portfolioCalculations;
    }

    public BrokerSyncResponse sync(VerifiedOwnerScope owner, BrokerId broker) {
        BrokerAdapter adapter = adapters.get(broker);
        var snapshot = readOnlyClient.fetch(owner, broker);
        var cash = adapter.availableCash(snapshot.account()).orElse(null);
        var holdingInputs = adapter.holdings(snapshot.holdings());
        var positionInputs = adapter.positions(snapshot.positions());
        PortfolioSummary holdings = portfolioCalculations.calculate(holdingInputs);
        PortfolioSummary positions = portfolioCalculations.calculate(positionInputs);
        var combinedInputs = new ArrayList<HoldingInput>(holdingInputs);
        positionInputs.stream()
            .map(input -> new HoldingInput(
                input.symbol(),
                "Trading",
                input.quantity(),
                input.averageCost(),
                input.marketPrice()
            ))
            .forEach(combinedInputs::add);
        PortfolioSummary portfolio = portfolioCalculations.calculate(combinedInputs);
        return new BrokerSyncResponse(
            broker,
            cash,
            holdings,
            positions,
            portfolio,
            snapshot.fetchedAt() == null ? Instant.now() : snapshot.fetchedAt()
        );
    }
}
