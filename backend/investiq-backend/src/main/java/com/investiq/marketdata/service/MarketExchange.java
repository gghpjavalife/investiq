package com.investiq.marketdata.service;

import java.util.Locale;
import java.util.Optional;

public enum MarketExchange {
    NSE,
    BSE;

    public static Optional<MarketExchange> fromInstrumentExchange(String value) {
        if (value == null) {
            return Optional.empty();
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "NSE", "XNSE", "NSE_EQ", "NSE_FO", "NSE_CD", "NSE_COM" ->
                Optional.of(NSE);
            case "BSE", "XBOM", "BSE_EQ", "BSE_FO", "BSE_CD", "BSE_COM" ->
                Optional.of(BSE);
            default -> Optional.empty();
        };
    }

    public String officialDomain() {
        return this == NSE ? "nseindia.com" : "bseindia.com";
    }
}
