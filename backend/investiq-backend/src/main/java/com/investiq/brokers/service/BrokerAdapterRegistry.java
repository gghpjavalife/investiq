package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerDescriptor;
import com.investiq.brokers.model.BrokerConnectionStatus;
import com.investiq.brokers.model.BrokerId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class BrokerAdapterRegistry {
    private final Map<BrokerId, BrokerAdapter> adapters;

    public BrokerAdapterRegistry(List<BrokerAdapter> adapters) {
        this.adapters = adapters.stream().collect(Collectors.toUnmodifiableMap(
            BrokerAdapter::id,
            adapter -> adapter
        ));
    }

    public List<BrokerDescriptor> descriptors() {
        return adapters.values().stream()
            .map(adapter -> new BrokerDescriptor(
                adapter.id(),
                adapter.displayName(),
                adapter.authMethod(),
                Set.copyOf(adapter.capabilities()),
                BrokerConnectionStatus.DISCONNECTED,
                "Connection status has not been checked."
            ))
            .sorted(java.util.Comparator.comparing(BrokerDescriptor::displayName))
            .toList();
    }

    public BrokerAdapter get(BrokerId broker) {
        BrokerAdapter adapter = adapters.get(broker);
        if (adapter == null) {
            throw new IllegalArgumentException("Unsupported broker.");
        }
        return adapter;
    }
}
