package com.investiq.brokers.model;

import jakarta.validation.constraints.AssertTrue;

public record BrokerConnectRequest(
    @AssertTrue(message = "Explicit consent is required before storing broker tokens.")
    boolean consentToStoreCredentials
) {
}
