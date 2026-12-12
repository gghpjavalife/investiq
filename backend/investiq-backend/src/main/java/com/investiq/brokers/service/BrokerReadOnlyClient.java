package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;

public interface BrokerReadOnlyClient {
    BrokerReadOnlySnapshot fetch(String ownerId, BrokerId broker);
}
