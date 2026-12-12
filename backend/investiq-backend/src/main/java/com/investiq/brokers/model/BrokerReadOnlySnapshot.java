package com.investiq.brokers.model;

import java.time.Instant;

public record BrokerReadOnlySnapshot(
    Object account,
    Object positions,
    Object holdings,
    Instant fetchedAt
) {
}
