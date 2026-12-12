package com.investiq.marketdata.service;

import com.investiq.marketdata.model.ProviderMarketDataSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class MockMarketDataProvider implements MarketDataProvider {
    private final MarketDataSnapshotRepository repository;

    public MockMarketDataProvider(MarketDataSnapshotRepository repository) {
        this.repository = repository;
    }

    @Override
    public String providerName() {
        return "InvestIQ deterministic fixture";
    }

    @Override
    public Optional<ProviderMarketDataSnapshot> snapshot(String canonicalInstrumentKey) {
        return repository.findByInstrumentKey(canonicalInstrumentKey);
    }

    @Override
    public List<Map<String, Object>> searchInstruments(String query) {
        return repository.searchInstruments(query);
    }
}
