package com.investiq.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.intelligence.dto.AiAnalysisRequest;
import com.investiq.intelligence.dto.AiProviderRequest;
import com.investiq.intelligence.dto.EquityThesisBatchRequest;
import com.investiq.intelligence.dto.EquityThesisBatchResponse;
import com.investiq.intelligence.dto.EquityThesisRequest;
import com.investiq.intelligence.dto.IntelligenceResponse;
import com.investiq.intelligence.dto.PortfolioThesisRequest;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.portfolio.model.CachedEquityThesis;
import com.investiq.portfolio.model.PublishedEquityScannerCatalog;
import com.investiq.portfolio.model.PublishedEquityScannerRow;
import com.investiq.portfolio.model.PublishedEquityScannerRows;
import com.investiq.portfolio.repository.TursoResearchRepository;
import com.investiq.security.VerifiedOwnerScope;
import java.util.Arrays;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class IntelligenceAnalysisService {
    private static final String DEFAULT_GEMINI_MODEL = "gemini-3.8-flash";
    private static final long EQUITY_THESIS_CACHE_TTL_SECONDS = 15 * 60;
    private static final int EQUITY_THESIS_CHUNK_SIZE = 30;
    private static final int EQUITY_THESIS_MAX_CONCURRENCY = 3;
    private final AiProviderAdapter provider;
    private final AiResponseNormalizer normalizer;
    private final AiCredentialProvider credentials;
    private final GeminiPortfolioThesisProvider gemini;
    private final TursoResearchRepository researchRepository;
    private final ObjectMapper objectMapper;
    private final Map<String, CachedEquityThesis> equityThesisMemoryCache =
        new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<CacheResult>> equityThesisInFlight =
        new ConcurrentHashMap<>();

    @Autowired
    public IntelligenceAnalysisService(
        AiProviderAdapter provider,
        AiResponseNormalizer normalizer,
        AiCredentialProvider credentials,
        GeminiPortfolioThesisProvider gemini,
        ObjectMapper objectMapper,
        TursoResearchRepository researchRepository
    ) {
        this.provider = provider;
        this.normalizer = normalizer;
        this.credentials = credentials;
        this.gemini = gemini;
        this.researchRepository = researchRepository;
        this.objectMapper = objectMapper;
    }

    public IntelligenceAnalysisService(
        AiProviderAdapter provider,
        AiResponseNormalizer normalizer,
        AiCredentialProvider credentials,
        GeminiPortfolioThesisProvider gemini
    ) {
        this(provider, normalizer, credentials, gemini, new ObjectMapper(), null);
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

    public ObjectNode equityThesis(
        VerifiedOwnerScope owner,
        EquityThesisRequest request
    ) {
        if (request == null || request.instrumentKey() == null
            || request.instrumentKey().isBlank()) {
            throw new AiConfigurationValidationException(
                "A verified account and equity thesis request are required."
            );
        }
        EquityThesisBatchResponse response = equityThesisBatch(
            owner,
            new EquityThesisBatchRequest(
                List.of(request.instrumentKey()),
                List.of(request.instrumentKey()),
                request.configurationId(),
                request.providerId(),
                request.model()
            )
        );
        if (!response.failures().isEmpty()) {
            throw new AiConfigurationValidationException(
                response.failures().getFirst().message()
            );
        }
        return (ObjectNode) response.results().getFirst().thesis();
    }

    public EquityThesisBatchResponse equityThesisBatch(
        VerifiedOwnerScope owner,
        EquityThesisBatchRequest request
    ) {
        validateEquityThesisRequest(owner, request);
        List<String> candidateKeys = normalizedKeys(request.instrumentKeys());
        List<String> requestedKeys = normalizedKeys(request.requestedInstrumentKeys());
        if (candidateKeys.isEmpty() || requestedKeys.isEmpty()
            || candidateKeys.size() != request.instrumentKeys().size()
            || requestedKeys.size() != request.requestedInstrumentKeys().size()) {
            throw new AiConfigurationValidationException(
                "Stage 4 requires unique, non-empty instrument keys."
            );
        }
        if (!new LinkedHashSet<>(candidateKeys).containsAll(requestedKeys)) {
            throw new AiConfigurationValidationException(
                "Every requested AI thesis must belong to the screened candidate list."
            );
        }

        String model = request.model() == null || request.model().isBlank()
            ? DEFAULT_GEMINI_MODEL
            : request.model().strip();
        if (!model.matches("[A-Za-z0-9._-]{1,200}")) {
            throw new AiConfigurationValidationException(
                "The Gemini model identifier is invalid."
            );
        }
        PublishedEquityScannerRows publishedRows =
            researchRepository.findPublishedEquityScannerRows(candidateKeys);
        if (!"AVAILABLE".equals(publishedRows.status())) {
            throw new AiConfigurationValidationException(
                publishedRows.message() == null
                    ? "The active published scanner candidate set is incomplete."
                    : publishedRows.message()
            );
        }
        Map<String, PublishedEquityScannerRow> rowsByKey = new LinkedHashMap<>();
        for (PublishedEquityScannerRow row : publishedRows.rows()) {
            rowsByKey.put(normalizeInstrumentKey(row.instrumentKey()), row);
        }
        if (rowsByKey.size() != candidateKeys.size()) {
            throw new AiConfigurationValidationException(
                "The active published scanner candidate set is incomplete."
            );
        }

        List<PublishedEquityScannerRow> screenedPeers = candidateKeys.stream()
            .map(rowsByKey::get)
            .filter(this::isStage2Eligible)
            .toList();
        Map<String, EquityThesisBatchResponse.Failure> failures = new LinkedHashMap<>();
        List<PreparedEquityThesis> prepared = new ArrayList<>();
        for (String key : requestedKeys) {
            PublishedEquityScannerRow selected = rowsByKey.get(key);
            if (selected == null) {
                failures.put(key, new EquityThesisBatchResponse.Failure(
                    key, "The listing is not in the active published scanner snapshot."
                ));
            } else if (!isStage2Eligible(selected)) {
                failures.put(key, new EquityThesisBatchResponse.Failure(
                    key, "AI Thesis is available only for stocks that passed the Stage 2 Jev gate."
                ));
            } else {
                try {
                    prepared.add(new PreparedEquityThesis(
                        key,
                        governedEquityPayload(selected, screenedPeers)
                    ));
                } catch (AiConfigurationValidationException exception) {
                    failures.put(key, new EquityThesisBatchResponse.Failure(
                        key, exception.getMessage()
                    ));
                }
            }
        }
        if (prepared.isEmpty()) {
            return responseInRequestOrder(requestedKeys, Map.of(), failures);
        }

        AiCredentialProvider.AiCredential credential = credentials.resolve(
            owner,
            request.configurationId(),
            request.providerId()
        ).orElseThrow(() -> new AiConfigurationValidationException(
            "No usable Gemini key is saved for this configuration."
        ));
        try (credential) {
            char[] apiKey = credential.value();
            try {
                Map<String, EquityThesisBatchResponse.Result> results =
                    evaluateEquityTheses(prepared, apiKey, model, failures);
                return responseInRequestOrder(requestedKeys, results, failures);
            } finally {
                Arrays.fill(apiKey, '\0');
            }
        }
    }

    private void validateEquityThesisRequest(
        VerifiedOwnerScope owner,
        EquityThesisBatchRequest request
    ) {
        if (owner == null || request == null) {
            throw new AiConfigurationValidationException(
                "A verified account and equity thesis request are required."
            );
        }
        if (!"GEMINI".equals(request.providerId())) {
            throw new AiConfigurationValidationException(
                "Equity AI Thesis currently supports the Gemini provider only."
            );
        }
        if (request.configurationId() == null || request.configurationId().isBlank()) {
            throw new AiConfigurationValidationException(
                "Configure Gemini in User Settings before requesting an equity thesis."
            );
        }
        if (researchRepository == null) {
            throw new AiConfigurationValidationException(
                "The published equity scanner source is not available."
            );
        }
        if (request.instrumentKeys() == null || request.instrumentKeys().isEmpty()
            || request.instrumentKeys().size() > 10_000
            || request.requestedInstrumentKeys() == null
            || request.requestedInstrumentKeys().isEmpty()
            || request.requestedInstrumentKeys().size() > 10_000) {
            throw new AiConfigurationValidationException(
                "Stage 4 requires a bounded non-empty candidate selection."
            );
        }
    }

    private List<String> normalizedKeys(List<String> keys) {
        List<String> normalized = keys.stream()
            .map(this::normalizeInstrumentKey)
            .toList();
        if (normalized.stream().anyMatch(String::isBlank)
            || new LinkedHashSet<>(normalized).size() != normalized.size()) {
            return List.of();
        }
        return normalized;
    }

    private Map<String, EquityThesisBatchResponse.Result> evaluateEquityTheses(
        List<PreparedEquityThesis> prepared,
        char[] apiKey,
        String model,
        Map<String, EquityThesisBatchResponse.Failure> failures
    ) {
        Map<String, EquityThesisBatchResponse.Result> results = new ConcurrentHashMap<>();
        ExecutorService executor = Executors.newFixedThreadPool(
            Math.min(EQUITY_THESIS_MAX_CONCURRENCY, prepared.size())
        );
        try {
            for (int start = 0; start < prepared.size(); start += EQUITY_THESIS_CHUNK_SIZE) {
                List<PreparedEquityThesis> chunk = prepared.subList(
                    start,
                    Math.min(start + EQUITY_THESIS_CHUNK_SIZE, prepared.size())
                );
                List<Future<ThesisEvaluation>> futures = chunk.stream()
                    .map(item -> executor.submit(
                        () -> evaluateOneEquityThesis(item, apiKey, model)
                    ))
                    .toList();
                for (Future<ThesisEvaluation> future : futures) {
                    try {
                        ThesisEvaluation evaluation = future.get();
                        if (evaluation.failure() == null) {
                            results.put(evaluation.instrumentKey(), evaluation.result());
                        } else {
                            failures.put(evaluation.instrumentKey(), evaluation.failure());
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AiConfigurationValidationException(
                            "Stage 4 was interrupted before all selected stocks were processed."
                        );
                    } catch (ExecutionException exception) {
                        throw new AiConfigurationValidationException(
                            "Stage 4 could not complete its bounded AI batch."
                        );
                    }
                }
            }
        } finally {
            executor.shutdownNow();
        }
        return results;
    }

    private ThesisEvaluation evaluateOneEquityThesis(
        PreparedEquityThesis prepared,
        char[] apiKey,
        String model
    ) {
        try {
            CacheResult cached = generateCachedEquityThesis(
                prepared.instrumentKey(),
                prepared.payload(),
                apiKey,
                model
            );
            return new ThesisEvaluation(
                prepared.instrumentKey(),
                new EquityThesisBatchResponse.Result(
                    prepared.instrumentKey(),
                    cached.cacheSource(),
                    Instant.ofEpochSecond(cached.createdAtEpochSeconds()),
                    cached.cacheWarning(),
                    cached.thesis()
                ),
                null
            );
        } catch (RuntimeException exception) {
            String message = exception.getMessage();
            return new ThesisEvaluation(
                prepared.instrumentKey(),
                null,
                new EquityThesisBatchResponse.Failure(
                    prepared.instrumentKey(),
                    message == null || message.isBlank()
                        ? "AI thesis generation failed for this stock."
                        : message
                )
            );
        }
    }

    private CacheResult generateCachedEquityThesis(
        String instrumentKey,
        ObjectNode payload,
        char[] apiKey,
        String model
    ) {
        String cacheKey = equityThesisCacheKey(instrumentKey, payload, apiKey, model);
        CompletableFuture<CacheResult> current = new CompletableFuture<>();
        CompletableFuture<CacheResult> existing = equityThesisInFlight.putIfAbsent(
            cacheKey, current
        );
        if (existing != null) {
            return awaitCachedThesis(existing);
        }
        String leaseKey = "ai_thesis:" + cacheKey;
        String leaseOwner = UUID.randomUUID().toString();
        boolean leaseAcquired = false;
        try {
            CacheResult cached = readFreshCachedEquityThesis(cacheKey, payload);
            if (cached != null) {
                current.complete(cached);
                return cached;
            }
            Boolean lease = researchRepository.tryAcquireEquityThesisLease(
                leaseKey,
                leaseOwner,
                Instant.now().getEpochSecond(),
                Instant.now().getEpochSecond() + 180
            );
            if (Boolean.FALSE.equals(lease)) {
                long deadline = System.nanoTime() + 90_000_000_000L;
                while (System.nanoTime() < deadline) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AiResponseException(
                            "AI thesis generation was interrupted."
                        );
                    }
                    cached = readFreshCachedEquityThesis(cacheKey, payload);
                    if (cached != null) {
                        current.complete(cached);
                        return cached;
                    }
                    lease = researchRepository.tryAcquireEquityThesisLease(
                        leaseKey,
                        leaseOwner,
                        Instant.now().getEpochSecond(),
                        Instant.now().getEpochSecond() + 180
                    );
                    if (Boolean.TRUE.equals(lease)) {
                        break;
                    }
                    if (lease == null) {
                        break;
                    }
                }
                if (!Boolean.TRUE.equals(lease)) {
                    throw new AiResponseException(
                        "Timed out waiting for the equity AI thesis generation."
                    );
                }
            }
            leaseAcquired = Boolean.TRUE.equals(lease);
            cached = readFreshCachedEquityThesis(cacheKey, payload);
            if (cached != null) {
                current.complete(cached);
                return cached;
            }

            char[] requestKey = apiKey.clone();
            String rawResponse;
            try {
                rawResponse = gemini.generateEquityThesis(payload, requestKey, model);
            } finally {
                Arrays.fill(requestKey, '\0');
            }
            ObjectNode thesis = normalizer.normalizeEquityThesis(rawResponse, payload);
            long createdAt = Instant.now().getEpochSecond();
            CachedEquityThesis memoryEntry = new CachedEquityThesis(thesis, createdAt);
            equityThesisMemoryCache.put(cacheKey, memoryEntry);
            String cacheWarning = saveEquityThesisCache(
                cacheKey,
                instrumentKey,
                thesis,
                createdAt
            )
                ? null
                : "This thesis could not be persisted to the shared research cache.";
            CacheResult result = new CacheResult(
                thesis,
                "LIVE_LLM",
                createdAt,
                cacheWarning
            );
            current.complete(result);
            return result;
        } catch (RuntimeException exception) {
            current.completeExceptionally(exception);
            throw exception;
        } finally {
            if (leaseAcquired) {
                researchRepository.releaseEquityThesisLease(leaseKey, leaseOwner);
            }
            equityThesisInFlight.remove(cacheKey, current);
        }
    }

    private CacheResult readFreshCachedEquityThesis(
        String cacheKey,
        ObjectNode payload
    ) {
        Optional<CachedEquityThesis> cached =
            researchRepository.findCachedEquityThesis(cacheKey);
        if (cached.isEmpty()) {
            cached = Optional.ofNullable(equityThesisMemoryCache.get(cacheKey));
        }
        if (cached.isEmpty() || !isFresh(cached.get())) {
            equityThesisMemoryCache.remove(cacheKey);
            return null;
        }
        try {
            ObjectNode normalized = normalizer.normalizeEquityThesis(
                cached.get().thesis().toString(),
                payload
            );
            equityThesisMemoryCache.put(cacheKey, cached.get());
            return new CacheResult(
                normalized,
                "CACHE",
                cached.get().createdAtEpochSeconds(),
                null
            );
        } catch (AiResponseException exception) {
            equityThesisMemoryCache.remove(cacheKey);
            return null;
        }
    }

    private CacheResult awaitCachedThesis(CompletableFuture<CacheResult> future) {
        try {
            return future.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AiResponseException("AI thesis generation was interrupted.");
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            throw cause instanceof RuntimeException runtime
                ? runtime
                : new AiResponseException("AI thesis generation failed.");
        }
    }

    private boolean isFresh(CachedEquityThesis cached) {
        long age = Instant.now().getEpochSecond() - cached.createdAtEpochSeconds();
        return age >= 0 && age < EQUITY_THESIS_CACHE_TTL_SECONDS;
    }

    private boolean saveEquityThesisCache(
        String cacheKey,
        String instrumentKey,
        ObjectNode thesis,
        long createdAt
    ) {
        try {
            return researchRepository.saveCachedEquityThesis(
                cacheKey,
                instrumentKey,
                objectMapper.writeValueAsString(thesis),
                createdAt
            );
        } catch (Exception exception) {
            return false;
        }
    }

    private String equityThesisCacheKey(
        String instrumentKey,
        ObjectNode payload,
        char[] apiKey,
        String model
    ) {
        try {
            String context = objectMapper.writeValueAsString(payload);
            String keyFingerprint = sha256(new String(apiKey));
            String digest = sha256(model + "\n" + keyFingerprint + "\n" + context);
            return normalizeInstrumentKey(instrumentKey) + ":" + digest;
        } catch (Exception exception) {
            throw new AiConfigurationValidationException(
                "The governed equity snapshot could not be fingerprinted."
            );
        }
    }

    private String sha256(String value) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder encoded = new StringBuilder(digest.length * 2);
        for (byte item : digest) {
            encoded.append(String.format("%02x", item));
        }
        return encoded.toString();
    }

    private EquityThesisBatchResponse responseInRequestOrder(
        List<String> requestedKeys,
        Map<String, EquityThesisBatchResponse.Result> results,
        Map<String, EquityThesisBatchResponse.Failure> failures
    ) {
        List<EquityThesisBatchResponse.Result> orderedResults = new ArrayList<>();
        List<EquityThesisBatchResponse.Failure> orderedFailures = new ArrayList<>();
        for (String key : requestedKeys) {
            if (results.containsKey(key)) {
                orderedResults.add(results.get(key));
            } else if (failures.containsKey(key)) {
                orderedFailures.add(failures.get(key));
            }
        }
        return new EquityThesisBatchResponse(
            List.copyOf(orderedResults),
            List.copyOf(orderedFailures),
            requestedKeys.size(),
            orderedResults.size() + orderedFailures.size()
        );
    }

    private boolean isStage2Eligible(PublishedEquityScannerRow row) {
        if (row == null || !Boolean.TRUE.equals(row.stage2Passed())
            || !isExpectedInstrumentKey(row.instrumentKey(), row.exchange())) {
            return false;
        }
        Map<String, Object> decision = objectValue(row.decision());
        return Boolean.TRUE.equals(decision.get("passed"))
            && !technicalFeatures(row).isEmpty();
    }

    private Map<String, Object> technicalFeatures(PublishedEquityScannerRow row) {
        Map<String, Object> decisionFeatures =
            objectValue(objectValue(row.decision()).get("features"));
        return decisionFeatures.isEmpty() ? objectValue(row.features()) : decisionFeatures;
    }

    private boolean isExpectedInstrumentKey(String key, String exchange) {
        if (key == null || exchange == null || exchange.isBlank()) {
            return false;
        }
        String normalizedExchange = exchange.trim().toUpperCase(java.util.Locale.ROOT);
        String prefix = normalizedExchange + "_EQ|";
        String normalizedKey = normalizeInstrumentKey(key);
        return normalizedKey.startsWith(prefix)
            && normalizedKey.length() > prefix.length();
    }

    private String symbolBase(String symbol) {
        if (symbol == null) {
            return "";
        }
        return symbol.trim()
            .toUpperCase(java.util.Locale.ROOT)
            .replaceFirst("\\.(NS|BO)$", "");
    }

    private Map<String, Object> quoteFields(Map<String, Object> quote) {
        List<String> fields = List.of(
            "last_price",
            "open",
            "high",
            "low",
            "close",
            "volume",
            "vwap",
            "bid_ask_spread_pct",
            "lower_circuit",
            "upper_circuit",
            "is_circuit_locked"
        );
        Map<String, Object> selected = new LinkedHashMap<>();
        for (String field : fields) {
            if (quote.get(field) != null) {
                selected.put(field, quote.get(field));
            }
        }
        return selected;
    }

    private ObjectNode compactNews(Map<String, Object> news) {
        if (!"OK".equals(news.get("status"))) {
            return objectMapper.createObjectNode();
        }
        ObjectNode compact = objectMapper.createObjectNode();
        for (String field : List.of(
            "sector",
            "industry",
            "target_mean_price",
            "target_high_price",
            "target_low_price",
            "recommendation_key",
            "analyst_count"
        )) {
            putValue(compact, field, news.get(field));
        }
        ArrayNode headlines = compact.putArray("recent_headlines");
        Object rawHeadlines = news.get("recent_headlines");
        if (rawHeadlines instanceof List<?> values) {
            values.stream()
                .limit(5)
                .map(this::objectValue)
                .map(item -> item.get("title"))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(title -> !title.isBlank())
                .forEach(headlines::add);
        }
        return compact;
    }

    private void putValue(ObjectNode target, String name, Object value) {
        if (value == null) {
            target.putNull(name);
        } else {
            target.set(name, objectMapper.valueToTree(value));
        }
    }

    private ObjectNode governedEquityPayload(
        PublishedEquityScannerRow selected,
        List<PublishedEquityScannerRow> screenedPeers
    ) {
        Map<String, Object> quote = selected.quote();
        Object rawQuoteKey = quote.get("instrument_key");
        if (rawQuoteKey instanceof String quoteKey
            && !normalizeInstrumentKey(quoteKey).equals(
                normalizeInstrumentKey(selected.instrumentKey())
            )) {
            throw new AiConfigurationValidationException(
                "The published quote does not match the selected listing."
            );
        }
        Object circuitValue = quote.get("is_circuit_locked");
        if (Boolean.TRUE.equals(selected.isLocked())
            || (circuitValue != null && !Boolean.FALSE.equals(booleanValue(circuitValue)))) {
            throw new AiConfigurationValidationException(
                "AI Thesis is unavailable for a circuit-locked listing."
            );
        }
        Object lastPrice = quote.get("last_price");
        Double spot = finiteNumber(lastPrice);
        if (spot == null || spot <= 0) {
            throw new AiConfigurationValidationException(
                "A valid published Stage 1 quote is required for AI Thesis."
            );
        }
        long quoteTimestamp = epochSeconds(firstPresent(
            quote.get("fetched_at"),
            quote.get("timestamp")
        ));
        if (quoteTimestamp <= 0) {
            throw new AiConfigurationValidationException(
                "The published Stage 1 quote timestamp is unavailable."
            );
        }
        long now = Instant.now().getEpochSecond();
        if (quoteTimestamp > now) {
            throw new AiConfigurationValidationException(
                "The published Stage 1 quote timestamp is in the future."
            );
        }
        long quoteAge = now - quoteTimestamp;

        Map<String, Object> enrichment = objectValue(selected.enrichment());
        if (enrichment.isEmpty()) {
            Map<String, Object> derivatives = Map.of(
                "status", Boolean.FALSE.equals(selected.isFno()) ? "NOT_FNO" : "UNAVAILABLE"
            );
            enrichment = Map.of(
                "derivatives", derivatives,
                "news_and_consensus", Map.of("status", "UNAVAILABLE")
            );
        }
        Map<String, Object> macroSource = objectValue(selected.macro());
        boolean hasNestedMacro = macroSource.containsKey("macro");
        Map<String, Object> macro = hasNestedMacro
            ? objectValue(macroSource.get("macro"))
            : macroSource;
        List<String> caveats = new ArrayList<>();
        if (quoteAge > 900) {
            caveats.add(
                "STAGE1_QUOTE_STALE (" + quoteAge
                    + "s; freshness threshold 900s)"
            );
        }
        if (macroSource.isEmpty() || hasNestedMacro && macro.isEmpty()) {
            caveats.add("MACRO_ANCHORS_UNAVAILABLE");
        } else if (epochSeconds(firstPresent(
            selected.macroFetchedAt(),
            firstPresent(macroSource.get("fetched_at"), macroSource.get("updated_at"))
        )) <= 0) {
            caveats.add("MACRO_TIMESTAMP_UNAVAILABLE");
        }
        if (selected.fundamentals() == null || selected.fundamentals().isEmpty()) {
            caveats.add("FUNDAMENTALS_PENDING_OR_UNAVAILABLE");
        }
        if (isFalsy(enrichment.get("fetched_at"))
            || !(enrichment.get("derivatives") instanceof Map<?, ?>)
            || !(enrichment.get("news_and_consensus") instanceof Map<?, ?>)) {
            caveats.add(
                "Stage 3 data is not enriched in DB yet; do not infer options, analyst "
                    + "consensus, or recent headlines."
            );
        }
        long macroTimestamp = epochSeconds(firstPresent(
            selected.macroFetchedAt(),
            firstPresent(macroSource.get("fetched_at"), macroSource.get("updated_at"))
        ));
        if (macroTimestamp > now) {
            throw new AiConfigurationValidationException(
                "The published Stage 0 macro timestamp is in the future."
            );
        }
        long enrichmentTimestamp = epochSeconds(enrichment.get("fetched_at"));
        if (enrichmentTimestamp > now) {
            throw new AiConfigurationValidationException(
                "The published Stage 3 enrichment timestamp is in the future."
            );
        }
        if (enrichmentTimestamp <= 0) {
            caveats.add("STAGE3_ENRICHMENT_TIMESTAMP_UNAVAILABLE");
        }
        addUnavailableCaveat(caveats, enrichment.get("derivatives"), "DERIVATIVES");
        addUnavailableCaveat(caveats, enrichment.get("news_and_consensus"), "NEWS_CONSENSUS");

        Map<String, Object> decision = objectValue(selected.decision());
        Map<String, Object> decisionFeatures = technicalFeatures(selected);
        Map<String, Object> news = objectValue(enrichment.get("news_and_consensus"));
        ObjectNode compactNews = compactNews(news);
        Map<String, Object> quoteFields = quoteFields(quote);

        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("instrument_key", normalizeInstrumentKey(selected.instrumentKey()));
        payload.put("symbol", symbolBase(selected.ticker()));
        payload.put("exchange", selected.exchange().trim().toUpperCase(java.util.Locale.ROOT));
        payload.set("macro_anchors", objectMapperNode(macro));
        payload.set("live_quote", objectMapperNode(quoteFields));
        payload.set("technical_features", objectMapperNode(decisionFeatures));
        ObjectNode gatekeeper = objectMapper.createObjectNode();
        gatekeeper.put("passed", Boolean.TRUE.equals(selected.stage2Passed()));
        putValue(gatekeeper, "signal_tier", decision.get("signal_tier"));
        putValue(gatekeeper, "score", decision.get("score"));
        Object rejectReasons = decision.get("reject_reasons");
        gatekeeper.set(
            "reject_reasons",
            objectMapper.valueToTree(rejectReasons == null ? List.of() : rejectReasons)
        );
        payload.set("gatekeeper_summary", gatekeeper);
        if (selected.fundamentals() != null && !selected.fundamentals().isEmpty()) {
            payload.set("fundamentals", objectMapperNode(selected.fundamentals()));
        }
        Map<String, Object> derivatives = objectValue(enrichment.get("derivatives"));
        if ("OK".equals(derivatives.get("status"))) {
            payload.set("derivatives", objectMapperNode(derivatives));
        }
        if (!compactNews.isEmpty()) {
            payload.set("news_and_consensus", compactNews);
        }
        ArrayNode candidates = payload.putArray("screened_candidates");
        for (PublishedEquityScannerRow peer : screenedPeers) {
            Map<String, Object> peerDecision = objectValue(peer.decision());
            Map<String, Object> peerFeatures = technicalFeatures(peer);
            Map<String, Object> peerQuote = objectValue(peer.quote());
            ObjectNode candidate = candidates.addObject();
            candidate.put(
                "symbol",
                peer.exchange() != null && "BSE".equalsIgnoreCase(peer.exchange())
                    ? symbolBase(peer.ticker()) + ".BO"
                    : symbolBase(peer.ticker())
            );
            candidate.put("exchange", peer.exchange());
            putValue(candidate, "gatekeeper_tier", peerDecision.get("signal_tier"));
            putValue(candidate, "gatekeeper_score", peerDecision.get("score"));
            putValue(
                candidate,
                "last_price",
                firstPresent(peerQuote.get("last_price"), peerFeatures.get("last_price"))
            );
            putValue(candidate, "rsi_14", peerFeatures.get("rsi_14"));
            putValue(candidate, "adx_14", peerFeatures.get("adx_14"));
            putValue(candidate, "relative_volume_20d", peerFeatures.get("rvol_20"));
        }
        ObjectNode staleness = payload.putObject("data_staleness_seconds");
        putAge(staleness, "stage0_macro_age_s", macroTimestamp, now);
        staleness.put("stage1_quote_age_s", quoteAge);
        putAge(staleness, "stage3_enrichment_age_s", enrichmentTimestamp, now);
        payload.set("missing_data_caveats", objectMapperNode(caveats));
        return payload;
    }

    private void addUnavailableCaveat(
        List<String> caveats,
        Object value,
        String label
    ) {
        Map<String, Object> source = objectValue(value);
        if (!"OK".equals(source.get("status"))) {
            caveats.add(label + "_UNAVAILABLE ("
                + source.getOrDefault("status", "NOT_LOADED") + ")");
        }
    }

    private Object firstPresent(Object first, Object second) {
        return first == null || first instanceof String text && text.isBlank()
            ? second
            : first;
    }

    private void putAge(ObjectNode target, String name, Object value, long now) {
        long timestamp = epochSeconds(value);
        if (timestamp <= 0) {
            target.putNull(name);
        } else {
            target.put(name, Math.max(0, now - timestamp));
        }
    }

    private boolean isFalsy(Object value) {
        return value == null
            || Boolean.FALSE.equals(value)
            || value instanceof String text && text.isEmpty()
            || value instanceof Number number && number.doubleValue() == 0
            || value instanceof Collection<?> collection && collection.isEmpty()
            || value instanceof Map<?, ?> map && map.isEmpty();
    }

    private long epochSeconds(Object value) {
        if (value instanceof Number number) {
            double timestamp = number.doubleValue();
            if (!Double.isFinite(timestamp) || timestamp <= 0) {
                return -1;
            }
            return (long) (timestamp > 100_000_000_000d ? timestamp / 1000d : timestamp);
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                double numeric = Double.parseDouble(text);
                return epochSeconds(numeric);
            } catch (NumberFormatException ignored) {
                try {
                    return Instant.parse(text).getEpochSecond();
                } catch (DateTimeParseException exception) {
                    try {
                        return OffsetDateTime.parse(text).toInstant().getEpochSecond();
                    } catch (DateTimeParseException ignoredOffset) {
                        return -1;
                    }
                }
            }
        }
        return -1;
    }

    private Double finiteNumber(Object value) {
        if (value instanceof Number number) {
            double parsed = number.doubleValue();
            return Double.isFinite(parsed) ? parsed : null;
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                double parsed = Double.parseDouble(text);
                return Double.isFinite(parsed) ? parsed : null;
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return null;
    }

    private Boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        if (value instanceof String text) {
            return "true".equalsIgnoreCase(text) || "1".equals(text);
        }
        return null;
    }

    private Map<String, Object> objectValue(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, Object> normalized = new java.util.LinkedHashMap<>();
        map.forEach((key, item) -> {
            if (key instanceof String text) {
                normalized.put(text, item);
            }
        });
        return normalized;
    }

    private JsonNode objectMapperNode(Object value) {
        return objectMapper.valueToTree(value);
    }

    private String normalizeInstrumentKey(String key) {
        return key == null
            ? ""
            : key.trim().toUpperCase(java.util.Locale.ROOT).replace(':', '|');
    }

    private record PreparedEquityThesis(String instrumentKey, ObjectNode payload) {
    }

    private record CacheResult(
        JsonNode thesis,
        String cacheSource,
        long createdAtEpochSeconds,
        String cacheWarning
    ) {
    }

    private record ThesisEvaluation(
        String instrumentKey,
        EquityThesisBatchResponse.Result result,
        EquityThesisBatchResponse.Failure failure
    ) {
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
