package com.investiq.marketdata.service;

import com.investiq.marketdata.model.OhlcvBar;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class YahooChartPayloadAdapter {
    private final MarketDataNormalizer normalizer;

    public YahooChartPayloadAdapter(MarketDataNormalizer normalizer) {
        this.normalizer = normalizer;
    }

    public List<OhlcvBar> normalizeDailyHistory(Map<String, Object> payload) {
        return normalizer.normalizeYahooChart(payload);
    }
}
