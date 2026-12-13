package com.investiq.brokers.model;

import java.util.Map;

public record BrokerConfigurationRequest(
    boolean consentToStoreCredentials,
    Map<String, String> credentials
) {
}
