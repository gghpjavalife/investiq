package com.investiq.equities;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.equities.model.ScannerRow;
import com.investiq.equities.pipeline.ScannerPipelineResponse;
import com.investiq.equities.pipeline.ScannerPipelineService;
import com.investiq.equities.pipeline.ScannerStageStatus;
import com.investiq.equities.service.EquityScannerService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScannerPipelineServiceTests {
    private final ScannerPipelineService service =
        new ScannerPipelineService(new EquityScannerService());

    @Test
    void completedFixturePassesThroughAllStages() {
        ScannerRow row = new ScannerRow(
            "abc", "nse_eq:INE000A01001", "HOLD", 100.0, 60.0,
            150_000.0, 1.2, 2.0, 90.0, 12, 12, true
        );
        Map<String, Map<String, Object>> quotes = Map.of(
            "NSE_EQ|INE000A01001",
            Map.of("last_price", 100.0, "volume", 100_000,
                "bid_ask_spread_pct", 0.1, "is_circuit_locked", false)
        );
        Map<String, Map<String, Object>> features = Map.of(
            "NSE_EQ|INE000A01001",
            Map.of("adx_14", 25.0, "choppiness_14", 50.0)
        );
        Map<String, Map<String, Object>> fundamentals = Map.of(
            "NSE_EQ|INE000A01001",
            Map.of("piotroski_f_score", 7, "altman_z_score", 3.2,
                "promoter_pledge_pct", 4)
        );
        Map<String, Map<String, Object>> enrichment = Map.of(
            "NSE_EQ|INE000A01001", Map.of("status", "READY")
        );
        Map<String, Map<String, Object>> theses = Map.of(
            "NSE_EQ|INE000A01001",
            Map.of("stance", "BUY", "confidence_score", 0.9)
        );

        ScannerPipelineResponse response = service.run(
            List.of(row),
            quotes,
            features,
            fundamentals,
            enrichment,
            theses
        );

        assertThat(response.stages()).extracting(stage -> stage.status())
            .containsExactly(
                ScannerStageStatus.COMPLETED,
                ScannerStageStatus.COMPLETED,
                ScannerStageStatus.COMPLETED,
                ScannerStageStatus.PARTIAL,
                ScannerStageStatus.COMPLETED
            );
        assertThat(response.rankedResults()).hasSize(1);
    }

    @Test
    void missingUniverseStopsLaterStages() {
        ScannerPipelineResponse response = service.run(
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Map.of()
        );

        assertThat(response.stages().getFirst().status())
            .isEqualTo(ScannerStageStatus.FAILED);
        assertThat(response.stages()).hasSize(5);
        assertThat(response.stages()).allMatch(stage ->
            stage.stage() == 0 || stage.status() == ScannerStageStatus.SKIPPED);
    }

    @Test
    void stage2RejectsCircuitLockedAndLowVolume() {
        ScannerRow row = new ScannerRow(
            "ABC", "NSE_EQ|ABC", "HOLD", 100.0, 60.0,
            100_000.0, 1.0, 1.0, 90.0, 10, 10, true
        );
        Map<String, Map<String, Object>> quotes = Map.of(
            "NSE_EQ|ABC",
            Map.of("last_price", 10.0, "volume", 100,
                "bid_ask_spread_pct", 1.0, "is_circuit_locked", true)
        );

        ScannerPipelineResponse response = service.run(
            List.of(row),
            quotes,
            Map.of("NSE_EQ|ABC", Map.of("adx_14", 12.0, "choppiness_14", 70.0)),
            Map.of(),
            Map.of(),
            Map.of()
        );

        assertThat(response.stages().get(2).status())
            .isEqualTo(ScannerStageStatus.PARTIAL);
        assertThat(response.stages().get(2).itemCount()).isZero();
        assertThat(response.rankedResults()).isEmpty();
    }
}
