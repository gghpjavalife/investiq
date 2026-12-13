package com.investiq.brokers.model;

import com.investiq.portfolio.model.PortfolioSummary;
import java.math.BigDecimal;
import java.time.Instant;

public record BrokerSyncResponse(
    BrokerId broker,
    BigDecimal availableCash,
    PortfolioSummary holdings,
    PortfolioSummary positions,
    PortfolioSummary portfolio,
    Instant fetchedAt
) {
}
