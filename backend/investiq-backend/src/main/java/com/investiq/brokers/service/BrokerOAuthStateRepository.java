package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import java.time.Instant;
import java.util.Optional;

public interface BrokerOAuthStateRepository {
    void save(String stateDigest, PendingOAuthState state, Instant now);

    Optional<PendingOAuthState> consume(
        String stateDigest,
        String ownerId,
        BrokerId broker,
        Instant now
    );

    record PendingOAuthState(String ownerId, BrokerId broker, Instant expiresAt) {
    }
}
