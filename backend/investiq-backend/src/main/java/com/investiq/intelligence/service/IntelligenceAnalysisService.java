package com.investiq.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.intelligence.dto.AiAnalysisRequest;
import com.investiq.intelligence.dto.AiProviderRequest;
import com.investiq.intelligence.dto.IntelligenceResponse;
import com.investiq.intelligence.dto.PortfolioThesisRequest;
import com.investiq.security.VerifiedOwnerScope;
import java.util.Arrays;
import java.time.Instant;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class IntelligenceAnalysisService {
    private static final String DEFAULT_GEMINI_MODEL = "gemini-3.8-flash";
    private final AiProviderAdapter provider;
    private final AiResponseNormalizer normalizer;
    private final AiCredentialProvider credentials;
    private final GeminiPortfolioThesisProvider gemini;

    @Autowired
    public IntelligenceAnalysisService(
        AiProviderAdapter provider,
        AiResponseNormalizer normalizer,
        AiCredentialProvider credentials,
        GeminiPortfolioThesisProvider gemini
    ) {
        this.provider = provider;
        this.normalizer = normalizer;
        this.credentials = credentials;
        this.gemini = gemini;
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

    public JsonNode portfolioThesis(
        VerifiedOwnerScope owner,
        PortfolioThesisRequest request
    ) {
        char[] requestKey = request == null ? null : request.apiKey();
        try {
            return generatePortfolioThesis(owner, request, requestKey);
        } finally {
            if (requestKey != null) {
                Arrays.fill(requestKey, '\0');
            }
        }
    }

    private JsonNode generatePortfolioThesis(
        VerifiedOwnerScope owner,
        PortfolioThesisRequest request,
        char[] oneTimeKey
    ) {
        requireLocalOwner(owner);
        if (request == null || !"GEMINI".equals(request.providerId())) {
            throw new AiConfigurationValidationException(
                "Portfolio AI Thesis currently supports the Gemini provider only."
            );
        }
        JsonNode payload = request.portfolioPayload();
        if (payload == null || !payload.isObject()) {
            throw new AiConfigurationValidationException(
                "A governed portfolio snapshot is required."
            );
        }
        String model = request.model() == null || request.model().isBlank()
            ? DEFAULT_GEMINI_MODEL
            : request.model().strip();
        AiCredentialProvider.AiCredential credential;
        if (oneTimeKey != null && oneTimeKey.length > 0) {
            credential = new EphemeralAiCredential(oneTimeKey);
        } else {
            if (request.configurationId() == null || request.configurationId().isBlank()) {
                throw new AiConfigurationValidationException(
                    "Configure Gemini in User Settings or provide a key for this request only."
                );
            }
            credential = credentials.resolve(
                owner,
                request.configurationId(),
                request.providerId()
            ).orElseThrow(() -> new AiConfigurationValidationException(
                "No usable Gemini key is saved for this configuration."
            ));
        }

        try (credential) {
            char[] apiKey = credential.value();
            String response;
            try {
                response = gemini.generate(payload, apiKey, model);
            } finally {
                Arrays.fill(apiKey, '\0');
            }
            return normalizer.normalizePortfolioThesis(response, payload);
        }
    }

    private void requireLocalOwner(VerifiedOwnerScope owner) {
        if (owner == null || !"local".equals(owner.value())) {
            throw new AccessDeniedException(
                "Portfolio AI Thesis is available only in local mode."
            );
        }
    }

    private static final class EphemeralAiCredential
        implements AiCredentialProvider.AiCredential {
        private final char[] value;
        private boolean closed;

        private EphemeralAiCredential(char[] value) {
            this.value = value.clone();
            Arrays.fill(value, '\0');
        }

        @Override
        public char[] value() {
            if (closed) {
                throw new IllegalStateException("Credential material is no longer available.");
            }
            return value.clone();
        }

        @Override
        public void close() {
            if (!closed) {
                Arrays.fill(value, '\0');
                closed = true;
            }
        }
    }
}
