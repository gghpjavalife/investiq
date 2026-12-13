package com.investiq.brokers.model;

import com.investiq.portfolio.model.PortfolioSummary;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

public record BrokerSyncResponse(
    BrokerId broker,
    BigDecimal availableCash,
    PortfolioSummary holdings,
    PortfolioSummary positions,
    PortfolioSummary portfolio,
    Instant fetchedAt,
    PortfolioSummary mutualFunds,
    BrokerAccountIdentity accountIdentity,
    Instant attemptedAt,
    Instant lastSuccessfulSyncAt,
    Instant nextAutoRefreshAt,
    Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> feedDiagnostics
) {
    public BrokerSyncResponse {
        feedDiagnostics = Map.copyOf(feedDiagnostics);
    }
}
