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
    Optional<BrokerSecret> load(VerifiedOwnerScope owner, String credentialId);

    CredentialMetadata metadata(VerifiedOwnerScope owner, String credentialId);

    void store(VerifiedOwnerScope owner, String credentialId, BrokerSecret secret);

    void delete(VerifiedOwnerScope owner, String credentialId);

    void deleteByPrefix(VerifiedOwnerScope owner, String credentialIdPrefix);

    default Optional<BrokerSecret> load(VerifiedOwnerScope owner, BrokerId broker) {
        return load(owner, broker.name());
    }

    default CredentialMetadata metadata(VerifiedOwnerScope owner, BrokerId broker) {
        return metadata(owner, broker.name());
    }

    default void store(VerifiedOwnerScope owner, BrokerId broker, BrokerSecret secret) {
        store(owner, broker.name(), secret);
    }

    default void delete(VerifiedOwnerScope owner, BrokerId broker) {
        delete(owner, broker.name());
    }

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
