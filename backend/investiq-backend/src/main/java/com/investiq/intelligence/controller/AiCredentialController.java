package com.investiq.intelligence.controller;

import com.investiq.intelligence.dto.AiCredentialSaveRequest;
import com.investiq.intelligence.dto.AiCredentialStatusResponse;
import com.investiq.intelligence.dto.EquityThesisBatchRequest;
import com.investiq.intelligence.dto.EquityThesisBatchResponse;
import com.investiq.intelligence.dto.EquityThesisRequest;
import com.investiq.intelligence.dto.PortfolioThesisRequest;
import com.investiq.intelligence.service.AiCredentialProvider;
import com.investiq.intelligence.service.IntelligenceAnalysisService;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.shared.dto.ApiResponse;
import java.util.Arrays;
import org.springframework.security.core.Authentication;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/intelligence")
public class AiCredentialController {
    private final AiCredentialProvider credentials;
    private final IntelligenceAnalysisService analysis;
    private final AuthenticatedOwnerResolver owners;

    public AiCredentialController(
        AiCredentialProvider credentials,
        IntelligenceAnalysisService analysis,
        AuthenticatedOwnerResolver owners
    ) {
        this.credentials = credentials;
        this.analysis = analysis;
        this.owners = owners;
    }

    @GetMapping("/credentials/{configurationId}")
    public ApiResponse<AiCredentialStatusResponse> status(
        @PathVariable String configurationId,
        @RequestParam String providerId,
        Authentication authentication
    ) {
        var status = credentials.status(
            owners.resolveScope(authentication),
            configurationId,
            providerId
        );
        return ApiResponse.success(new AiCredentialStatusResponse(
            configurationId,
            providerId,
            status.configured(),
            status.storageAvailable(),
            status.expired(),
            status.expiresAt()
        ));
    }

    @PutMapping("/credentials")
    public ApiResponse<AiCredentialStatusResponse> save(
        @RequestBody AiCredentialSaveRequest request,
        Authentication authentication
    ) {
        if (request == null) {
            throw new com.investiq.intelligence.service.AiConfigurationValidationException(
                "AI provider configuration is required."
            );
        }
        char[] apiKey = request.apiKey();
        try {
            credentials.store(
                owners.resolveScope(authentication),
                request.configurationId(),
                request.providerId(),
                apiKey,
                request.consentToStoreCredentials()
            );
        } finally {
            if (apiKey != null) {
                Arrays.fill(apiKey, '\0');
            }
        }
        var status = credentials.status(
            owners.resolveScope(authentication),
            request.configurationId(),
            request.providerId()
        );
        return ApiResponse.success(new AiCredentialStatusResponse(
            request.configurationId(),
            request.providerId(),
            status.configured(),
            status.storageAvailable(),
            status.expired(),
            status.expiresAt()
        ));
    }

    @DeleteMapping("/credentials/{configurationId}")
    public ApiResponse<AiCredentialStatusResponse> remove(
        @PathVariable String configurationId,
        @RequestParam String providerId,
        Authentication authentication
    ) {
        var owner = owners.resolveScope(authentication);
        credentials.delete(owner, configurationId);
        var status = credentials.status(owner, configurationId, providerId);
        return ApiResponse.success(new AiCredentialStatusResponse(
            configurationId,
            providerId,
            status.configured(),
            status.storageAvailable(),
            status.expired(),
            status.expiresAt()
        ));
    }

    @PostMapping("/portfolio-thesis")
    public ApiResponse<com.fasterxml.jackson.databind.JsonNode> portfolioThesis(
        @RequestBody PortfolioThesisRequest request,
        Authentication authentication
    ) {
        char[] apiKey = request == null ? null : request.apiKey();
        try {
            return ApiResponse.success(
                analysis.portfolioThesis(owners.resolveScope(authentication), request)
            );
        } finally {
            if (apiKey != null) {
                Arrays.fill(apiKey, '\0');
            }
        }
    }

    @PostMapping("/equity-thesis")
    public ApiResponse<com.fasterxml.jackson.databind.JsonNode> equityThesis(
        @Valid @RequestBody EquityThesisRequest request,
        Authentication authentication
    ) {
        return ApiResponse.success(
            analysis.equityThesis(owners.resolveScope(authentication), request)
        );
    }

    @PostMapping("/equity-thesis/batch")
    public ApiResponse<EquityThesisBatchResponse> equityThesisBatch(
        @Valid @RequestBody EquityThesisBatchRequest request,
        Authentication authentication
    ) {
        return ApiResponse.success(
            analysis.equityThesisBatch(owners.resolveScope(authentication), request)
        );
    }
}
