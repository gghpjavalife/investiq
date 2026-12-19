package com.investiq.equities.pipeline;

import com.investiq.equities.model.ScannerFilters;
import com.investiq.equities.model.ScannerResult;
import com.investiq.equities.model.ScannerRow;
import com.investiq.equities.service.JevEligibilityPolicy;
import com.investiq.equities.service.EquityScannerService;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.portfolio.repository.TursoResearchRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ScannerPipelineService {
    private final EquityScannerService scannerService;
    private final TursoResearchRepository researchRepository;

    @Autowired
    public ScannerPipelineService(
        EquityScannerService scannerService,
        TursoResearchRepository researchRepository
    ) {
        this.scannerService = scannerService;
        this.researchRepository = researchRepository;
    }

    public ScannerPipelineService(EquityScannerService scannerService) {
        this(scannerService, null);
    }

    public PublishedEquityScannerCatalog publishedCatalog() {
        if (researchRepository == null) {
            throw new IllegalStateException("The scanner research source is not configured.");
        }
        return researchRepository.findPublishedEquityScannerCatalog();
    }

    public PublishedEquityScannerRows publishedRows(List<String> instrumentKeys) {
        return publishedRows(instrumentKeys, null);
    }

    public PublishedEquityScannerRows publishedRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint
    ) {
        return publishedRows(
            instrumentKeys,
            activeAccessTokenFingerprint,
            JevEligibilityPolicy.Settings.defaults()
        );
    }

    public PublishedEquityScannerRows publishedRows(
        List<String> instrumentKeys,
        String activeAccessTokenFingerprint,
        JevEligibilityPolicy.Settings jevSettings
    ) {
        if (researchRepository == null) {
            throw new IllegalStateException("The scanner research source is not configured.");
        }
        return researchRepository.findPublishedEquityScannerRows(
            instrumentKeys,
            activeAccessTokenFingerprint,
            jevSettings
        );
    }

    public ScannerPipelineResponse run(
        List<ScannerRow> universe,
        Map<String, Map<String, Object>> quotes,
        Map<String, Map<String, Object>> features,
        Map<String, Map<String, Object>> fundamentals,
        Map<String, Map<String, Object>> enrichment,
        Map<String, Map<String, Object>> theses
    ) {
        List<ScannerStageResult> stages = new ArrayList<>();

        List<ScannerRow> stage0 = canonicalizeUniverse(universe);
        stages.add(stage0.isEmpty()
            ? new ScannerStageResult(0, "Universe", ScannerStageStatus.FAILED, 0,
                List.of("Universe is empty"))
            : new ScannerStageResult(0, "Universe", ScannerStageStatus.COMPLETED,
                stage0.size(), List.of()));

        if (stage0.isEmpty()) {
            stages.addAll(skippedStages(1));
            return new ScannerPipelineResponse(stages, List.of());
        }

        Map<String, Map<String, Object>> normalizedQuotes = normalizeQuotes(quotes);
        int quoteCount = 0;
        for (ScannerRow listing : stage0) {
            if (normalizedQuotes.containsKey(normalizeKey(listing.instrumentKey()))) {
                quoteCount++;
            }
        }
        ScannerStageStatus stage1Status = quoteCount == stage0.size()
            ? ScannerStageStatus.COMPLETED
            : quoteCount == 0
                ? ScannerStageStatus.FAILED
                : ScannerStageStatus.PARTIAL;
        stages.add(new ScannerStageResult(
            1,
            "Live pulse",
            stage1Status,
            quoteCount,
            stage1Status == ScannerStageStatus.COMPLETED
                ? List.of()
                : List.of("Missing quote data")
        ));

        if (quoteCount == 0) {
            stages.addAll(skippedStages(2));
            return new ScannerPipelineResponse(stages, List.of());
        }

        List<ScannerRow> passedStage2 = new ArrayList<>();
        List<String> stage2Messages = new ArrayList<>();
        for (ScannerRow listing : stage0) {
            String key = normalizeKey(listing.instrumentKey());
            Map<String, Object> quote = normalizedQuotes.get(key);
            if (quote == null) {
                stage2Messages.add(key + ": missing quote");
                continue;
            }
            Map<String, Object> feature = valueMap(features, key);
            Map<String, Object> fundamental = valueMap(fundamentals, key);
            if (passesStage2Gate(quote, feature, fundamental)) {
                passedStage2.add(listing);
            } else {
                stage2Messages.add(key + ": rejected");
            }
        }
        stages.add(new ScannerStageResult(
            2,
            "Technical screen",
            passedStage2.isEmpty() ? ScannerStageStatus.PARTIAL : ScannerStageStatus.COMPLETED,
            passedStage2.size(),
            stage2Messages
        ));

        if (passedStage2.isEmpty()) {
            stages.addAll(skippedStages(3));
            return new ScannerPipelineResponse(stages, List.of());
        }

        int enrichedCount = 0;
        for (ScannerRow listing : passedStage2) {
            String key = normalizeKey(listing.instrumentKey());
            if (enrichment.containsKey(key)) {
                enrichedCount++;
            }
        }
        stages.add(new ScannerStageResult(
            3,
            "Enrichment",
            enrichment.isEmpty() ? ScannerStageStatus.SKIPPED : ScannerStageStatus.PARTIAL,
            enrichedCount,
            enrichment.isEmpty()
                ? List.of("External enrichment is deferred")
                : List.of()
        ));

        List<ScannerRow> stage4Rows = new ArrayList<>();
        List<String> stage4Messages = new ArrayList<>();
        for (ScannerRow listing : passedStage2) {
            String key = normalizeKey(listing.instrumentKey());
            Map<String, Object> thesis = valueMap(theses, key);
            if (thesis.isEmpty()) {
                stage4Messages.add(key + ": thesis unavailable");
                continue;
            }
            Double confidence = finiteDouble(thesis.get("confidence_score"));
            if (confidence == null) {
                stage4Messages.add(key + ": invalid confidence");
                continue;
            }
            String stance = String.valueOf(thesis.getOrDefault("stance", "HOLD"));
            stage4Rows.add(new ScannerRow(
                listing.ticker(),
                key,
                stance,
                listing.price(),
                listing.rsi14(),
                listing.averageVolume20(),
                listing.relativeVolume(),
                listing.atrPct(),
                listing.sma50(),
                listing.positiveSignals(),
                confidence.intValue(),
                true
            ));
        }
        stages.add(new ScannerStageResult(
            4,
            "AI thesis",
            stage4Rows.isEmpty() ? ScannerStageStatus.SKIPPED : ScannerStageStatus.COMPLETED,
            stage4Rows.size(),
            stage4Messages
        ));

        ScannerFilters open = ScannerFilters.openDefaults();
        List<ScannerResult> ranked = scannerService.rank(stage4Rows, open);
        return new ScannerPipelineResponse(stages, ranked);
    }

    private List<ScannerRow> canonicalizeUniverse(List<ScannerRow> universe) {
        if (universe == null) {
            return List.of();
        }
        Map<String, ScannerRow> unique = new LinkedHashMap<>();
        for (ScannerRow row : universe) {
            if (row == null) {
                continue;
            }
            String key = normalizeKey(row.instrumentKey());
            if (key.isEmpty()) {
                continue;
            }
            if (!unique.containsKey(key)
                || (key.startsWith("NSE_EQ|") && !unique.get(key).instrumentKey().startsWith("NSE_EQ|"))) {
                unique.put(key, new ScannerRow(
                    row.ticker() == null ? "" : row.ticker().trim().toUpperCase(Locale.ROOT),
                    key,
                    row.recommendation(),
                    row.price(),
                    row.rsi14(),
                    row.averageVolume20(),
                    row.relativeVolume(),
                    row.atrPct(),
                    row.sma50(),
                    row.positiveSignals(),
                    row.signalScore(),
                    row.passesFilters()
                ));
            }
        }
        return List.copyOf(unique.values());
    }

    private Map<String, Map<String, Object>> normalizeQuotes(
        Map<String, Map<String, Object>> quotes
    ) {
        if (quotes == null) {
            return Map.of();
        }
        Map<String, Map<String, Object>> normalized = new LinkedHashMap<>();
        quotes.forEach((key, value) ->
            normalized.put(normalizeKey(key), value == null ? Map.of() : value));
        return normalized;
    }

    private boolean passesStage2Gate(
        Map<String, Object> quote,
        Map<String, Object> features,
        Map<String, Object> fundamentals
    ) {
        Double price = finiteDouble(quote.get("last_price"));
        Double spread = finiteDouble(quote.get("bid_ask_spread_pct"));
        Double volume = finiteDouble(quote.get("volume"));
        Double adx = finiteDouble(features.get("adx_14"));
        Double choppiness = finiteDouble(features.get("choppiness_14"));
        Boolean circuit = quote.get("is_circuit_locked") instanceof Boolean locked && locked;

        if (Boolean.TRUE.equals(circuit)) {
            return false;
        }
        if (price != null && price < 20.0) {
            return false;
        }
        if (spread == null || spread < 0 || spread > 0.75) {
            return false;
        }
        if (volume == null || volume < 50_000) {
            return false;
        }
        if (adx == null || adx < 18.0) {
            return false;
        }
        if (choppiness == null || choppiness > 61.8) {
            return false;
        }
        Double piotroski = finiteDouble(fundamentals.get("piotroski_f_score"));
        Double altman = finiteDouble(fundamentals.get("altman_z_score"));
        Double pledge = finiteDouble(fundamentals.get("promoter_pledge_pct"));
        if (piotroski != null && piotroski < 4.0) {
            return false;
        }
        if (altman != null && altman < 1.81) {
            return false;
        }
        if (pledge != null && pledge > 25.0) {
            return false;
        }
        return true;
    }

    private Map<String, Object> valueMap(Map<String, Map<String, Object>> source, String key) {
        if (source == null) {
            return Map.of();
        }
        Map<String, Object> value = source.get(key);
        if (value == null) {
            value = source.get(key.replace("|", ":"));
        }
        return value == null ? Map.of() : value;
    }

    private Double finiteDouble(Object value) {
        if (value == null) {
            return null;
        }
        try {
            double parsed = Double.parseDouble(String.valueOf(value));
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private String normalizeKey(String key) {
        return key == null
            ? ""
            : key.trim().toUpperCase(Locale.ROOT).replace(':', '|');
    }

    private List<ScannerStageResult> skippedStages(int startStage) {
        List<ScannerStageResult> stages = new ArrayList<>();
        for (int stage = startStage; stage <= 4; stage++) {
            String name = switch (stage) {
                case 1 -> "Live pulse";
                case 2 -> "Technical screen";
                case 3 -> "Enrichment";
                default -> "AI thesis";
            };
            stages.add(new ScannerStageResult(
                stage,
                name,
                ScannerStageStatus.SKIPPED,
                0,
                List.of("Stopped before stage " + stage)
            ));
        }
        return stages;
    }
}
