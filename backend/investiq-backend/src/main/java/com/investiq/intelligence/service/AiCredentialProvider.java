package com.investiq.intelligence.service;

import java.util.Optional;

public interface AiCredentialProvider {
    Optional<AiCredential> resolve(String ownerId, String providerId);

    interface AiCredential extends AutoCloseable {
        char[] value();

        @Override
        void close();
    }
}
