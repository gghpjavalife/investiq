package com.investiq.equities.controller;

import com.investiq.equities.dto.ScannerRequest;
import com.investiq.equities.dto.ScannerPipelineRequest;
import com.investiq.equities.dto.ScannerSnapshotRowsRequest;
import com.investiq.equities.dto.ScannerResponse;
import com.investiq.equities.pipeline.ScannerPipelineResponse;
import com.investiq.equities.pipeline.ScannerPipelineService;
import com.investiq.equities.model.ScannerFilters;
import com.investiq.equities.model.ScannerResult;
import com.investiq.equities.model.ScannerRow;
import com.investiq.equities.service.EquityScannerService;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/equities/scanner")
public class EquityScannerController {
    private final EquityScannerService scannerService;
    private final ScannerPipelineService pipelineService;

    public EquityScannerController(
        EquityScannerService scannerService,
        ScannerPipelineService pipelineService
    ) {
        this.scannerService = scannerService;
        this.pipelineService = pipelineService;
    }

    @GetMapping("/snapshot/catalog")
    public ApiResponse<PublishedEquityScannerCatalog> publishedCatalog() {
        return ApiResponse.success(pipelineService.publishedCatalog());
    }

    @PostMapping("/snapshot/rows")
    public ApiResponse<PublishedEquityScannerRows> publishedRows(
        @Valid @RequestBody ScannerSnapshotRowsRequest request
    ) {
        return ApiResponse.success(
            pipelineService.publishedRows(request.instrumentKeys())
        );
    }

    @PostMapping("/results")
    public ApiResponse<ScannerResponse> results(
        @Valid @RequestBody ScannerRequest request
    ) {
        ScannerFilters filters = toFilters(request.filters());
        List<ScannerRow> rows = request.rows().stream()
            .map(row -> new ScannerRow(
                row.ticker(),
                row.instrumentKey(),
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
            ))
            .toList();
        List<ScannerResult> results = scannerService.rank(rows, filters);
        return ApiResponse.success(new ScannerResponse(results));
    }

    @PostMapping("/pipeline")
    public ApiResponse<ScannerPipelineResponse> pipeline(
        @Valid @RequestBody ScannerPipelineRequest request
    ) {
        List<ScannerRow> universe = request.universe().stream()
            .map(row -> new ScannerRow(
                row.ticker(),
                row.instrumentKey(),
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
            ))
            .toList();
        ScannerPipelineResponse response = pipelineService.run(
            universe,
            request.quotes(),
            request.features(),
            request.fundamentals(),
            request.enrichment(),
            request.theses()
        );
        return ApiResponse.success(response);
    }

    private ScannerFilters toFilters(com.investiq.equities.dto.ScannerFilterRequest request) {
        if (request == null) {
            return ScannerFilters.openDefaults();
        }
        return new ScannerFilters(
            valueOr(request.minimumPrice(), 0.0),
            valueOr(request.maximumPrice(), 1_000_000.0),
            valueOr(request.minimumRsi(), 0.0),
            valueOr(request.maximumRsi(), 100.0),
            valueOr(request.minimumAverageVolume(), 0.0),
            Boolean.TRUE.equals(request.requireAboveSma50()),
            valueOr(request.minimumRelativeVolume(), 0.0),
            valueOr(request.minimumAtrPct(), 0.0)
        );
    }

    private double valueOr(Double value, double fallback) {
        return value == null ? fallback : value;
    }
}
