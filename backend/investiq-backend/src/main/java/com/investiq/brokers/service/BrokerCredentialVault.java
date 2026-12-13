package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface BrokerCredentialVault {
    Optional<BrokerSecret> load(VerifiedOwnerScope owner, BrokerId broker);

    CredentialMetadata metadata(VerifiedOwnerScope owner, BrokerId broker);

    void store(VerifiedOwnerScope owner, BrokerId broker, BrokerSecret secret);

    void delete(VerifiedOwnerScope owner, BrokerId broker);

    default void revoke(VerifiedOwnerScope owner, BrokerId broker) {
        delete(owner, broker);
    }

    record CredentialMetadata(boolean present, Instant expiresAt) {
    }

    final class BrokerSecret implements AutoCloseable {
        private final Map<String, char[]> credentials;
        private final Instant expiresAt;
        private boolean closed;

        public BrokerSecret(Map<String, char[]> credentials, Instant expiresAt) {
            if (credentials == null || credentials.isEmpty() || credentials.size() > 64) {
                throw new IllegalArgumentException("Credential fields are invalid.");
            }
            credentials.forEach((name, value) -> {
                if (name == null || !name.matches("[A-Za-z0-9_.-]{1,64}")
                    || value == null || value.length == 0 || value.length > 16_384) {
                    throw new IllegalArgumentException("A credential field is invalid.");
                }
            });
            Map<String, char[]> copy = new LinkedHashMap<>();
            credentials.forEach((name, value) -> copy.put(name, value.clone()));
            this.credentials = copy;
            this.expiresAt = expiresAt;
        }

        public Set<String> credentialNames() {
            ensureOpen();
            return Set.copyOf(credentials.keySet());
        }

        public char[] credential(String name) {
            ensureOpen();
            char[] value = credentials.get(name);
            return value == null ? null : value.clone();
        }

        public Instant expiresAt() {
            return expiresAt;
        }

        @Override
        public void close() {
            if (!closed) {
                credentials.values().forEach(value -> Arrays.fill(value, '\0'));
                closed = true;
            }
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("Credential material is no longer available.");
            }
        }
    }
}
