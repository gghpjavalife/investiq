package com.investiq.marketdata.service;

import com.investiq.marketdata.model.ProviderMarketDataSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface MarketDataProvider {
    String providerName();

    Optional<ProviderMarketDataSnapshot> snapshot(String canonicalInstrumentKey);

    List<Map<String, Object>> searchInstruments(String query);
}
