package com.investiq.brokers.model;

import java.time.Instant;
import java.util.Map;

public record BrokerReadOnlySnapshot(
    Object account,
    Object positions,
    Object holdings,
    Object mutualFunds,
    BrokerAccountIdentity accountIdentity,
    Instant fetchedAt,
    Map<BrokerSyncFeed, BrokerSyncFeedDiagnostic> feedDiagnostics
) {
    public BrokerReadOnlySnapshot(
        Object account,
        Object positions,
        Object holdings,
        Instant fetchedAt
    ) {
        this(account, positions, holdings, null, null, fetchedAt, Map.of());
    }

    public BrokerReadOnlySnapshot {
        feedDiagnostics = Map.copyOf(feedDiagnostics);
    }
}
