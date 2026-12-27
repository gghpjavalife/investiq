package com.investiq.marketdata.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

public interface MarketDataPipelineSource {
    String sourceName(MarketDataPipelineDataset dataset);

    default boolean supports(MarketDataPipelineDataset dataset) {
        return false;
    }

    default boolean supports(
        MarketDataPipelineDataset dataset,
        String recordSource
    ) {
        return supports(dataset);
    }

    default Set<String> recordSources(MarketDataPipelineDataset dataset) {
        return Set.of(sourceName(dataset));
    }

    default void validateDailyHistoryV3Range(LocalDate fromDate, LocalDate toDate) {
        throw new UnsupportedOperationException(
            "The configured provider does not support Upstox V3 daily history."
        );
    }

    default String resolveDailyHistoryV3InstrumentKey(MarketDataInstrument instrument) {
        throw new UnsupportedOperationException(
            "The configured provider does not support Upstox V3 daily history."
        );
    }

    default List<MarketDataPipelineRecord> fetchDailyHistoryV3(
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        throw new UnsupportedOperationException(
            "The configured provider does not support Upstox V3 daily history."
        );
    }

    default List<MarketDataPipelineRecord> fetchDailyHistoryV3Once(
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        throw new UnsupportedOperationException(
            "The configured provider does not support single-attempt Upstox V3 history."
        );
    }

    default List<MarketDataPipelineRecord> fetchSource(
        MarketDataPipelineDataset dataset,
        String recordSource,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        return fetch(dataset, instruments, fromDate, toDate).stream()
            .filter(record -> record.sourceOverride() == null
                ? sourceName(dataset).equals(recordSource)
                : record.sourceOverride().equals(recordSource))
            .toList();
    }

    List<MarketDataPipelineRecord> fetch(
        MarketDataPipelineDataset dataset,
        List<MarketDataInstrument> instruments,
        LocalDate fromDate,
        LocalDate toDate
    );
}
