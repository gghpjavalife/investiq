package com.investiq.marketdata.service;

import com.investiq.marketdata.model.MarketQuote;
import com.investiq.marketdata.model.OhlcvBar;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class UpstoxMarketDataPayloadAdapter {
    private final MarketDataNormalizer normalizer;

    public UpstoxMarketDataPayloadAdapter(MarketDataNormalizer normalizer) {
        this.normalizer = normalizer;
    }

    public MarketQuote normalizeQuote(String instrumentKey, Map<String, Object> payload) {
        return normalizer.normalizeQuote(instrumentKey, payload);
    }

    public List<OhlcvBar> normalizeDailyCandles(List<?> payload) {
        return normalizer.normalizeDailyCandles(payload);
    }
}
