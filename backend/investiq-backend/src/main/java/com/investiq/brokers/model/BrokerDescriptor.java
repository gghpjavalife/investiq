package com.investiq.brokers.model;

import java.util.Set;

public record BrokerDescriptor(
    BrokerId id,
    String displayName,
    BrokerAuthMethod authMethod,
    Set<BrokerCapability> capabilities,
    BrokerConnectionStatus connectionStatus,
    String connectionMessage,
    boolean configurationSaved,
    boolean credentialStorageAvailable,
    boolean authorizationAvailable
) {
    public BrokerDescriptor(
        BrokerId id,
        String displayName,
        BrokerAuthMethod authMethod,
        Set<BrokerCapability> capabilities,
        BrokerConnectionStatus connectionStatus,
        String connectionMessage
    ) {
        this(
            id,
            displayName,
            authMethod,
            capabilities,
            connectionStatus,
            connectionMessage,
            false,
            false,
            false
        );
    }
}
