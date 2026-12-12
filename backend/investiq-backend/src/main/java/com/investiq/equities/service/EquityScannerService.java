package com.investiq.equities.service;

import com.investiq.equities.model.ScannerFilters;
import com.investiq.equities.model.ScannerResult;
import com.investiq.equities.model.ScannerRow;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class EquityScannerService {
    private static final Map<String, Integer> SIGNAL_RANK = Map.of(
        "STRONG BUY", 0,
        "BUY", 1,
        "WATCH", 2,
        "HOLD", 2,
        "SELL", 3,
        "STRONG SELL", 4
    );

    public boolean matchesFilters(ScannerRow row, ScannerFilters filters) {
        if (!isFinite(row.price()) || !isFinite(row.rsi14())) {
            return false;
        }
        if (row.price() < filters.minimumPrice()
            || row.price() > filters.maximumPrice()
            || row.rsi14() < filters.minimumRsi()
            || row.rsi14() > filters.maximumRsi()) {
            return false;
        }
        if (filters.minimumAverageVolume() > 0
            && (!isFinite(row.averageVolume20())
            || row.averageVolume20() < filters.minimumAverageVolume())) {
            return false;
        }
        if (filters.minimumRelativeVolume() > 0
            && (!isFinite(row.relativeVolume())
            || row.relativeVolume() < filters.minimumRelativeVolume())) {
            return false;
        }
        if (filters.minimumAtrPct() > 0
            && (!isFinite(row.atrPct())
            || row.atrPct() < filters.minimumAtrPct())) {
            return false;
        }
        return !filters.requireAboveSma50()
            || (isFinite(row.sma50()) && row.price() > row.sma50());
    }

    public List<ScannerResult> rank(List<ScannerRow> rows, ScannerFilters filters) {
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
            .filter(row -> row != null)
            .map(row -> new ScannerResult(
                normalizeTicker(row.ticker()),
                normalizeInstrumentKey(row.instrumentKey()),
                normalizeRecommendation(row.recommendation()),
                row.price(),
                row.rsi14(),
                valueOrZero(row.positiveSignals()),
                valueOrZero(row.signalScore()),
                matchesFilters(row, filters)
            ))
            .sorted(Comparator
                .comparing(
                    (ScannerResult result) -> result.passesFilters() ? 0 : 1
                )
                .thenComparing(
                    result -> SIGNAL_RANK.getOrDefault(result.recommendation(), 5),
                    Comparator.naturalOrder()
                )
                .thenComparing(
                    ScannerResult::positiveSignals,
                    Comparator.reverseOrder()
                )
                .thenComparing(
                    ScannerResult::signalScore,
                    Comparator.reverseOrder()
                )
                .thenComparing(
                    result -> result.ticker() == null
                        ? ""
                        : result.ticker().toLowerCase(Locale.ROOT)
                ))
            .toList();
    }

    public String confidenceBand(Double confidence) {
        if (confidence == null
            || !Double.isFinite(confidence)) {
            return "LOW";
        }
        if (confidence >= 0.8) {
            return "HIGH";
        }
        if (confidence >= 0.55) {
            return "MEDIUM";
        }
        return "LOW";
    }

    private boolean isFinite(Double value) {
        return value != null && Double.isFinite(value);
    }

    private int valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    private String normalizeTicker(String ticker) {
        return ticker == null ? "" : ticker.trim();
    }

    private String normalizeInstrumentKey(String instrumentKey) {
        return instrumentKey == null
            ? ""
            : instrumentKey.trim().toUpperCase().replace(':', '|');
    }

    private String normalizeRecommendation(String recommendation) {
        return recommendation == null
            ? "HOLD"
            : recommendation.trim().toUpperCase();
    }
}
