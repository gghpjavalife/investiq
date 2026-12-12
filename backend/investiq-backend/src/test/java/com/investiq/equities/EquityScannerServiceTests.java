package com.investiq.equities;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.equities.model.ScannerFilters;
import com.investiq.equities.model.ScannerResult;
import com.investiq.equities.model.ScannerRow;
import com.investiq.equities.service.EquityScannerService;
import java.util.List;
import org.junit.jupiter.api.Test;

class EquityScannerServiceTests {
    private final EquityScannerService service = new EquityScannerService();

    @Test
    void recommendedFiltersPreservePythonRules() {
        ScannerFilters filters = new ScannerFilters(
            20.0, 5000.0, 35.0, 70.0, 100_000.0, true, 0.0, 0.0
        );
        ScannerRow row = new ScannerRow(
            "ABC", "NSE_EQ|ABC", "BUY", 100.0, 60.0,
            150_000.0, 1.2, 2.0, 90.0, 12, 12, true
        );

        assertThat(service.matchesFilters(row, filters)).isTrue();
        assertThat(service.matchesFilters(
            new ScannerRow("ABC", "", "BUY", 100.0, 60.0,
                150_000.0, 1.2, 2.0, 110.0, 12, 12, true),
            filters
        )).isFalse();
    }

    @Test
    void missingRelativeVolumeAndAtrRemainUnavailable() {
        ScannerFilters filters = new ScannerFilters(
            0.0, 1_000_000.0, 0.0, 100.0, 0.0, false, 1.5, 2.0
        );
        ScannerRow row = new ScannerRow(
            "ABC", "", "HOLD", 100.0, 50.0,
            100_000.0, null, null, null, 0, 0, false
        );

        assertThat(service.matchesFilters(row, filters)).isFalse();
    }

    @Test
    void stage4RankingUsesVerifiedConfidenceBands() {
        assertThat(service.confidenceBand(0.9)).isEqualTo("HIGH");
        assertThat(service.confidenceBand(0.55)).isEqualTo("MEDIUM");
        assertThat(service.confidenceBand(0.54)).isEqualTo("LOW");
        assertThat(service.confidenceBand(Double.NaN)).isEqualTo("LOW");
    }

    @Test
    void scannerSortMatchesPythonTieBreaking() {
        ScannerFilters filters = new ScannerFilters(
            20.0, 5000.0, 35.0, 70.0, 100_000.0, true, 0.0, 0.0
        );
        List<ScannerRow> rows = List.of(
            new ScannerRow("Zulu", "NSE_EQ|ZULU", "BUY", 100.0, 60.0, 100_000.0, 1.0, 1.0, 90.0, 12, 12, true),
            new ScannerRow("abc", "NSE_EQ|LOWER", "STRONG BUY", 100.0, 60.0, 100_000.0, 1.0, 1.0, 90.0, 17, 17, true),
            new ScannerRow("ABC", "NSE_EQ|UPPER", "STRONG BUY", 100.0, 60.0, 100_000.0, 1.0, 1.0, 90.0, 17, 17, true),
            new ScannerRow("Medium", "NSE_EQ|MEDIUM", "BUY", 5001.0, 60.0, 100_000.0, 1.0, 1.0, 90.0, 12, 12, false),
            new ScannerRow("Low", "NSE_EQ|LOW", "HOLD", 5001.0, 60.0, 100_000.0, 1.0, 1.0, 90.0, 10, 10, false)
        );

        List<ScannerResult> ranked = service.rank(rows, filters);

        assertThat(ranked).extracting(ScannerResult::ticker)
            .containsExactly("abc", "ABC", "Zulu", "Medium", "Low");
    }
}
