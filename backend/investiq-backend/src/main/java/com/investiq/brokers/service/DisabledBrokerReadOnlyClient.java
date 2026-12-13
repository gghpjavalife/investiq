package com.investiq.brokers.service;

import com.investiq.brokers.exception.BrokerIntegrationUnavailableException;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.security.VerifiedOwnerScope;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    name = "investiq.brokers.read-only.enabled",
    havingValue = "false"
)
public class DisabledBrokerReadOnlyClient implements BrokerReadOnlyClient {
    @Override
    public BrokerReadOnlySnapshot fetch(
        VerifiedOwnerScope owner,
        BrokerId broker
    ) {
        throw new BrokerIntegrationUnavailableException();
    }
}
