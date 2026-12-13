package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.security.VerifiedOwnerScope;

public interface BrokerReadOnlyClient {
    BrokerReadOnlySnapshot fetch(VerifiedOwnerScope owner, BrokerId broker);

    default void clearAccountIdentity(VerifiedOwnerScope owner, BrokerId broker) {
    }
}
