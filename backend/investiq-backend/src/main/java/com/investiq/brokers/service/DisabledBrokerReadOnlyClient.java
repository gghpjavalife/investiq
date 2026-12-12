package com.investiq.brokers.service;

import com.investiq.brokers.exception.BrokerIntegrationUnavailableException;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import org.springframework.stereotype.Component;

@Component
public class DisabledBrokerReadOnlyClient implements BrokerReadOnlyClient {
    @Override
    public BrokerReadOnlySnapshot fetch(String ownerId, BrokerId broker) {
        throw new BrokerIntegrationUnavailableException();
    }
}
