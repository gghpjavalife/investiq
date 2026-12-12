package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class InMemoryBrokerOAuthStateRepository implements BrokerOAuthStateRepository {
    private final ConcurrentHashMap<String, PendingOAuthState> states = new ConcurrentHashMap<>();

    @Override
    public void save(String stateDigest, PendingOAuthState state, Instant now) {
        states.entrySet().removeIf(entry ->
            !entry.getValue().expiresAt().isAfter(now)
        );
        states.put(stateDigest, state);
    }

    @Override
    public Optional<PendingOAuthState> consume(
        String stateDigest,
        String ownerId,
        BrokerId broker,
        Instant now
    ) {
        PendingOAuthState stored = states.get(stateDigest);
        if (stored == null
            || !stored.ownerId().equals(ownerId)
            || stored.broker() != broker
            || !stored.expiresAt().isAfter(now)
            || !states.remove(stateDigest, stored)) {
            return Optional.empty();
        }
        return Optional.of(stored);
    }
}
