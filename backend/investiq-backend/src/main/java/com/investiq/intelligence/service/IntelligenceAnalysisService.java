package com.investiq.intelligence.service;

import com.investiq.intelligence.dto.AiAnalysisRequest;
import com.investiq.intelligence.dto.AiProviderRequest;
import com.investiq.intelligence.dto.IntelligenceResponse;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class IntelligenceAnalysisService {
    private final AiProviderAdapter provider;
    private final AiResponseNormalizer normalizer;

    public IntelligenceAnalysisService(
        AiProviderAdapter provider,
        AiResponseNormalizer normalizer
    ) {
        this.provider = provider;
        this.normalizer = normalizer;
    }

    public IntelligenceResponse analyze(AiAnalysisRequest request) {
        var providerResponse = provider.analyze(new AiProviderRequest(
            request.analysisType(),
            request.livePrices(),
            request.candidateTickers()
        ));
        Set<String> candidates = request.candidateTickers() == null
            ? null
            : new LinkedHashSet<>(request.candidateTickers());
        var normalized = normalizer.normalize(
            providerResponse.content(),
            providerResponse.provider(),
            request.livePrices(),
            candidates
        );
        List<String> warnings = normalized.rejectedTargetCount() == 0
            ? List.of()
            : List.of(
                normalized.rejectedTargetCount()
                    + " recommendation(s) were excluded because they were duplicate "
                    + "or lacked a supported authenticated live quote."
            );
        return new IntelligenceResponse(
            normalized.analysis(),
            providerResponse.provider(),
            providerResponse.model(),
            Instant.now(),
            warnings
        );
    }
}
