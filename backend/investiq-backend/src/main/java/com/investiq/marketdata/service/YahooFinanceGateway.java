package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public interface YahooFinanceGateway {
    JsonNode quoteSummary(String symbol, List<String> modules);

    JsonNode news(String symbol, int count);
}
