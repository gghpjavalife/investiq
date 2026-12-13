package com.investiq.intelligence.service;

import com.investiq.security.VerifiedOwnerScope;
import java.time.Instant;
import java.util.Optional;

public interface AiCredentialProvider {
    Optional<AiCredential> resolve(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId
    );

    CredentialStatus status(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId
    );

    boolean storageAvailable();

    void store(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId,
        char[] apiKey,
        boolean consent
    );

    void delete(VerifiedOwnerScope owner, String configurationId);

    void deleteAll(VerifiedOwnerScope owner);

    record CredentialStatus(
        boolean configured,
        boolean storageAvailable,
        boolean expired,
        Instant expiresAt
    ) {
    }

    interface AiCredential extends AutoCloseable {
        char[] value();

        @Override
        void close();
    }
}
