package com.investiq.marketdata.controller;

import com.investiq.marketdata.model.Instrument;
import com.investiq.marketdata.model.MarketDataSnapshot;
import com.investiq.marketdata.model.MarketDataStatusResponse;
import com.investiq.marketdata.model.MarketQuote;
import com.investiq.marketdata.model.OhlcvBar;
import com.investiq.marketdata.service.MarketDataService;
import com.investiq.shared.dto.ApiResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/market-data")
public class MarketDataController {
    private final MarketDataService service;

    public MarketDataController(MarketDataService service) {
        this.service = service;
    }

    @GetMapping("/status")
    public ApiResponse<MarketDataStatusResponse> status() {
        return ApiResponse.success(service.status());
    }

    @GetMapping("/quotes")
    public ApiResponse<MarketDataSnapshot<MarketQuote>> quote(
        @RequestParam String instrumentKey
    ) {
        return ApiResponse.success(service.quote(instrumentKey));
    }

    @GetMapping("/candles")
    public ApiResponse<MarketDataSnapshot<List<OhlcvBar>>> dailyCandles(
        @RequestParam String instrumentKey
    ) {
        return ApiResponse.success(service.dailyCandles(instrumentKey));
    }

    @GetMapping("/instruments")
    public ApiResponse<List<Instrument>> instruments(
        @RequestParam(defaultValue = "") String query
    ) {
        return ApiResponse.success(service.searchInstruments(query));
    }
}
