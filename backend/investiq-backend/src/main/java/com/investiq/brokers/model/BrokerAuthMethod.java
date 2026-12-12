package com.investiq.brokers.model;

public enum BrokerAuthMethod {
    UPSTOX_OAUTH2,
    ZERODHA_REQUEST_TOKEN,
    DHAN_CONSENT,
    ANGEL_ONE_CREDENTIAL_TOTP,
    CUSTOM_OPERATOR_CONFIG
}
