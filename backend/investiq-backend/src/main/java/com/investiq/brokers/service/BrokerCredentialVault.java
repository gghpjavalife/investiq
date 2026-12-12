package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import java.util.Optional;

public interface BrokerCredentialVault {
    Optional<BrokerSecret> load(String ownerId, BrokerId broker);

    void store(String ownerId, BrokerId broker, BrokerSecret secret);

    void delete(String ownerId, BrokerId broker);

    record BrokerSecret(char[] accessToken, char[] refreshToken) {
    }
}
