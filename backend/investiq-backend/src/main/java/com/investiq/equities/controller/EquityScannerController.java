package com.investiq.equities.controller;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerOAuthService;
import com.investiq.equities.dto.ScannerRequest;
import com.investiq.equities.dto.ScannerPipelineRequest;
import com.investiq.equities.dto.ScannerSnapshotRowsRequest;
import com.investiq.equities.dto.ScannerResponse;
import com.investiq.equities.dto.EquityReadSourceResponse;
import com.investiq.equities.dto.EquityScannerDetailsResponse;
import com.investiq.equities.dto.EquitySummaryPageResponse;
import com.investiq.equities.pipeline.ScannerPipelineResponse;
import com.investiq.equities.pipeline.ScannerPipelineService;
import com.investiq.equities.model.ScannerFilters;
import com.investiq.equities.model.ScannerResult;
import com.investiq.equities.model.ScannerRow;
import com.investiq.equities.service.JevEligibilityPolicy;
import com.investiq.equities.service.EquityScannerService;
import com.investiq.equities.service.EquityReadSourceProperties;
import com.investiq.equities.service.InvestiqEquityReadService;
import com.investiq.equities.exception.EquityReadPathException;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.shared.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/equities/scanner")
public class EquityScannerController {
    private final EquityScannerService scannerService;
    private final ScannerPipelineService pipelineService;
    private final BrokerOAuthService brokerOAuth;
    private final AuthenticatedOwnerResolver owners;
    private final EquityReadSourceProperties readSource;
    private final InvestiqEquityReadService investiqReadService;

    public EquityScannerController(
        EquityScannerService scannerService,
        ScannerPipelineService pipelineService,
        BrokerOAuthService brokerOAuth,
        AuthenticatedOwnerResolver owners,
        EquityReadSourceProperties readSource,
        InvestiqEquityReadService investiqReadService
    ) {
        this.scannerService = scannerService;
        this.pipelineService = pipelineService;
        this.brokerOAuth = brokerOAuth;
        this.owners = owners;
        this.readSource = readSource;
        this.investiqReadService = investiqReadService;
    }

    @GetMapping("/read-source")
    public ApiResponse<EquityReadSourceResponse> readSource() {
        return ApiResponse.success(new EquityReadSourceResponse(readSource.source()));
    }

    @GetMapping("/summaries")
    public ApiResponse<EquitySummaryPageResponse> summaries(
        @RequestParam(defaultValue = "all") String universe,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "10") int size,
        @RequestParam(defaultValue = "signal") String sort,
        @RequestParam(defaultValue = "desc") String direction,
        @RequestParam(required = false) String filters
    ) {
        return ApiResponse.success(
            investiqReadService.summaries(universe, page, size, sort, direction, filters)
        );
    }

    @GetMapping("/details/{instrumentKey}")
    public ApiResponse<EquityScannerDetailsResponse> details(
        @PathVariable String instrumentKey
    ) {
        return ApiResponse.success(investiqReadService.details(instrumentKey));
    }

    @GetMapping("/snapshot/catalog")
    public ApiResponse<PublishedEquityScannerCatalog> publishedCatalog() {
        if (readSource.isInvestiq()) {
            return ApiResponse.success(investiqReadService.catalog());
        }
        return ApiResponse.success(pipelineService.publishedCatalog());
    }

    @PostMapping("/snapshot/rows")
    public ApiResponse<PublishedEquityScannerRows> publishedRows(
        @Valid @RequestBody ScannerSnapshotRowsRequest request,
        Authentication authentication
    ) {
        requireLegacyReadSource();
        String activeTokenFingerprint = brokerOAuth.cachedAccessTokenFingerprint(
            owners.resolveScope(authentication),
            BrokerId.UPSTOX
        ).orElse(null);
        return ApiResponse.success(
            pipelineService.publishedRows(
                request.instrumentKeys(),
                activeTokenFingerprint,
                request.jevSettings() == null
                    ? JevEligibilityPolicy.Settings.defaults()
                    : request.jevSettings().toPolicySettings()
            )
        );
    }

    private void requireLegacyReadSource() {
        if (readSource.isInvestiq()) {
            throw new EquityReadPathException(
                HttpStatus.CONFLICT,
                "EQUITY_READ_SOURCE_INVESTIQ",
                "The legacy equity snapshot endpoint is disabled while InvestIQ reads are active."
            );
        }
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
