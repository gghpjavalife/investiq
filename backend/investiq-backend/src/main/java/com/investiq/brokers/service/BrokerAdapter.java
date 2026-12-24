package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerAuthMethod;
import com.investiq.brokers.model.BrokerCapability;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerMutualFundHolding;
import com.investiq.portfolio.model.HoldingInput;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface BrokerAdapter {
    BrokerId id();

    String displayName();

    BrokerAuthMethod authMethod();

    Set<BrokerCapability> capabilities();

    Optional<BigDecimal> availableCash(Object payload);

    List<HoldingInput> positions(Object payload);

    List<HoldingInput> holdings(Object payload);

    default List<BrokerMutualFundHolding> mutualFundHoldings(Object payload) {
        return List.of();
    }
}
