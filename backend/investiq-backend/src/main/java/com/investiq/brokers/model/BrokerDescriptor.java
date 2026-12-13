package com.investiq.brokers.model;

import java.util.Set;

public record BrokerDescriptor(
    BrokerId id,
    String displayName,
    BrokerAuthMethod authMethod,
    Set<BrokerCapability> capabilities,
    BrokerConnectionStatus connectionStatus,
    String connectionMessage
) {
}
