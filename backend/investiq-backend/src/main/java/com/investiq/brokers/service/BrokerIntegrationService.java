package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerSyncResponse;
import com.investiq.portfolio.model.PortfolioSummary;
import com.investiq.portfolio.service.PortfolioCalculationService;
import java.time.Instant;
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

    public BrokerSyncResponse sync(String ownerId, BrokerId broker) {
        BrokerAdapter adapter = adapters.get(broker);
        var snapshot = readOnlyClient.fetch(ownerId, broker);
        var cash = adapter.availableCash(snapshot.account()).orElse(null);
        PortfolioSummary holdings = portfolioCalculations.calculate(
            adapter.holdings(snapshot.holdings())
        );
        PortfolioSummary positions = portfolioCalculations.calculate(
            adapter.positions(snapshot.positions())
        );
        return new BrokerSyncResponse(
            broker,
            cash,
            holdings,
            positions,
            snapshot.fetchedAt() == null ? Instant.now() : snapshot.fetchedAt()
        );
    }
}
