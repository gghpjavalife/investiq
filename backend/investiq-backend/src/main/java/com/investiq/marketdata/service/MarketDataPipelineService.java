package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MarketDataPipelineService {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(MarketDataPipelineService.class);
    private static final int DEFAULT_HISTORY_WRITE_BATCH_SIZE = 5;
    private static final int MAX_HISTORY_WRITE_BATCH_SIZE = 25;
    public static final int MAX_TARGETED_QUOTE_INSTRUMENTS = 30;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int HISTORY_LOOKBACK_DAYS = 380;
    private static final int HISTORY_OVERLAP_DAYS = 3;
    private static final int MINIMUM_HISTORY_BARS = 260;
    private static final String PRIORITY_CHECKPOINT_SOURCE = "INVESTIQ_PRIORITY_STAGE3";
    static final String SHARED_ENRICHMENT_LEASE = "investiq-stage3-enrichment";
    private static final int PRIORITY_ENRICHMENT_WRITE_BATCH_SIZE = 25;
    private static final Duration CHECKPOINT_RESUME_MAX_AGE = Duration.ofHours(24);
    private static final String HISTORY_BACKFILL_CHECKPOINT_PREFIX =
        "UPSTOX_V3_HISTORY_BACKFILL";
    private static final int HISTORY_BACKFILL_WRITE_BATCH_SIZE = 100;
    private static final int HISTORY_BACKFILL_MAX_REQUESTS_PER_INVOCATION = 400;
    private static final int HISTORY_BACKFILL_MAX_SELECTED_INSTRUMENTS = 2_500;

    public record PriorityStage3RefreshResult(
        int selected,
        int due,
        int refreshed,
        int failures,
        boolean publicationPending
    ) { }

    public record HistoryBackfillDryRun(
        LocalDate fromDate,
        LocalDate toDate,
        int selectedInstrumentCount,
        int estimatedProviderRequests,
        int remainingProviderRequests,
        int persistenceBatchSize,
        int expectedPersistenceBatches,
        int maxRequestsPerInvocation,
        int expectedInvocations,
        String checkpointIdentity,
        String checkpointStatus,
        String resumeAfterInstrumentKey
    ) { }

    public record HistoryBackfillExecution(
        boolean complete,
        int selectedInstrumentCount,
        int providerRequestsThisInvocation,
        int emptyResponsesThisInvocation,
        int candlesAddedThisInvocation,
        int rowsWrittenThisInvocation,
        int remainingProviderRequests,
        String checkpointIdentity,
        String resumeAfterInstrumentKey
    ) { }

    private record HistoryBackfillPlan(
        LocalDate fromDate,
        LocalDate toDate,
        List<MarketDataInstrument> instruments,
        String selectionFingerprint,
        String checkpointIdentity,
        String checkpointSource,
        String checkpointStatus,
        String cursor,
        int completedProviderRequests,
        int emptyResponses,
        int candlesAdded,
        int rowsWritten
    ) { }

    private record QuoteCheckpointSnapshot(
        String completedAtValue,
        Instant completedAt,
        String sourceVersion
    ) { }

    private final MarketDataPipelineSource source;
    private final MarketDataPipelineStore store;
    private final MarketHoursService marketHours;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JobExecutionRepository executionRepository;
    private final int instrumentBatchSize;
    private final int historyWriteBatchSize;
    private final boolean pipelineFailureLoggingEnabled;
    private final CanonicalHistoryAttestationService historyAttestationService;

    @Autowired
    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        @Value("${investiq.market-data.instrument-batch-size:500}") int instrumentBatchSize,
        @Value("${investiq.market-data.history-write-batch-size:5}") int historyWriteBatchSize,
        @Value("${investiq.logging.pipeline-failures-enabled:false}")
            boolean pipelineFailureLoggingEnabled,
        CanonicalHistoryAttestationService historyAttestationService
    ) {
        if (instrumentBatchSize < 1 || instrumentBatchSize > 500) {
            throw new IllegalArgumentException(
                "Instrument batch size must be between 1 and 500."
            );
        }
        if (historyWriteBatchSize < 1
            || historyWriteBatchSize > MAX_HISTORY_WRITE_BATCH_SIZE) {
            throw new IllegalArgumentException(
                "History write batch size must be between 1 and 25."
            );
        }
        if (historyAttestationService == null) {
            throw new IllegalArgumentException(
                "Canonical history attestation service is required."
            );
        }
        this.source = source;
        this.store = store;
        this.marketHours = marketHours;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.executionRepository = executionRepository;
        this.instrumentBatchSize = instrumentBatchSize;
        this.historyWriteBatchSize = historyWriteBatchSize;
        this.pipelineFailureLoggingEnabled = pipelineFailureLoggingEnabled;
        this.historyAttestationService = historyAttestationService;
    }

    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        int instrumentBatchSize,
        int historyWriteBatchSize,
        boolean pipelineFailureLoggingEnabled
    ) {
        this(
            source,
            store,
            marketHours,
            objectMapper,
            clock,
            executionRepository,
            instrumentBatchSize,
            historyWriteBatchSize,
            pipelineFailureLoggingEnabled,
            new CanonicalHistoryAttestationService(
                store,
                marketHours,
                objectMapper,
                clock,
                executionRepository
            )
        );
    }

    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        int instrumentBatchSize
    ) {
        this(
            source,
            store,
            marketHours,
            objectMapper,
            clock,
            executionRepository,
            instrumentBatchSize,
            DEFAULT_HISTORY_WRITE_BATCH_SIZE,
            false
        );
    }

    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        int instrumentBatchSize
    ) {
        this(
            source,
            store,
            marketHours,
            objectMapper,
            clock,
            new InMemoryJobExecutionRepository(),
            instrumentBatchSize,
            DEFAULT_HISTORY_WRITE_BATCH_SIZE,
            false
        );
    }

    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        int instrumentBatchSize,
        int historyWriteBatchSize
    ) {
        this(
            source,
            store,
            marketHours,
            objectMapper,
            clock,
            new InMemoryJobExecutionRepository(),
            instrumentBatchSize,
            historyWriteBatchSize,
            false
        );
    }

    public int execute(String jobKey) {
        return execute(jobKey, false);
    }

    public int executeScheduled(String jobKey) {
        return execute(jobKey, "market-quotes-sync".equals(jobKey));
    }

    public String checkpointStatusForJob(String jobKey) {
        MarketDataPipelineDataset dataset = datasetForJob(jobKey);
        Set<String> checkpointSources = sourcesForJob(jobKey, dataset);
        if (checkpointSources.isEmpty()) {
            return "NOT_STARTED";
        }
        for (String checkpointSource : checkpointSources) {
            String status = store.loadCheckpointStatus(checkpointSource, dataset);
            if (!"SUCCEEDED".equals(status)) {
                return status == null || status.isBlank() ? "NOT_STARTED" : status;
            }
            JsonNode checkpoint = store.loadCheckpoint(checkpointSource, dataset);
            Instant completedAt = checkpoint == null
                ? null
                : parseCheckpointInstant(checkpoint.path("completed_at"));
            if (checkpoint == null
                || checkpoint.path("running").asBoolean(true)
                || completedAt == null
                || completedAt.isAfter(clock.instant())) {
                return "INCOMPLETE";
            }
        }
        return "SUCCEEDED";
    }

    private Instant parseCheckpointInstant(JsonNode value) {
        if (value == null || value.isNull() || value.asText().isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.asText());
        } catch (java.time.format.DateTimeParseException ignored) {
            return null;
        }
    }

    public int executeScheduled(String jobKey, List<String> instrumentKeys) {
        if (instrumentKeys == null) {
            return executeScheduled(jobKey);
        }
        if (!"market-quotes-sync".equals(jobKey)) {
            throw new IllegalArgumentException(
                "Explicit instrument selection is supported only for market-quotes-sync."
            );
        }
        return executeTargetedQuoteRefresh(instrumentKeys);
    }

    public static boolean isCanonicalInstrumentKey(String instrumentKey) {
        return instrumentKey != null
            && instrumentKey.matches("(NSE_EQ|BSE_EQ)\\|[^|\\s]+");
    }

    public CanonicalHistoryAttestationService.Attestation attestCanonicalHistory() {
        return historyAttestationService.attest();
    }

    private int executeTargetedQuoteRefresh(List<String> requestedKeys) {
        List<String> instrumentKeys = validateTargetedQuoteKeys(requestedKeys);
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        String sourceName = source.sourceName(dataset);
        if (!source.supports(dataset, sourceName)) {
            throw new IllegalStateException(
                "No configured provider adapter supports targeted EQUITY_QUOTES."
            );
        }

        List<MarketDataInstrument> instruments =
            store.loadActiveCanonicalInstrumentsByKeys(instrumentKeys);
        Set<String> expectedKeys = Set.copyOf(instrumentKeys);
        Set<String> selectedKeys = new java.util.HashSet<>();
        if (instruments == null) {
            throw new IllegalStateException(
                "The store returned a null targeted canonical instrument selection."
            );
        }
        for (MarketDataInstrument instrument : instruments) {
            if (instrument == null
                || !expectedKeys.contains(instrument.instrumentKey())
                || !selectedKeys.add(instrument.instrumentKey())) {
                throw new IllegalStateException(
                    "The store returned an unexpected or duplicate canonical instrument."
                );
            }
        }
        if (!selectedKeys.equals(expectedKeys)) {
            throw new IllegalArgumentException(
                "Every targeted key must identify an active canonical instrument."
            );
        }

        String catalogLastSucceededAt = currentQuoteCatalogLastSucceededAt();
        requireQuoteCatalogLastSucceededAt(instruments, catalogLastSucceededAt);
        QuoteCheckpointSnapshot quoteCheckpoint =
            requireCompletedQuoteCheckpoint(sourceName);
        Set<String> previouslyTargetedKeys = loadTargetedQuoteKeys(quoteCheckpoint);

        if (instruments.stream().anyMatch(this::isConfirmedMarketClosed)) {
            throw new IllegalStateException(
                "Targeted quote refresh is unavailable while an exchange is confirmed closed."
            );
        }

        List<MarketDataPipelineRecord> records =
            source.fetch(dataset, instruments, null, null);
        validatePartialBatch(dataset, instruments, records, sourceName);
        Set<String> returnedKeys = new java.util.HashSet<>();
        for (MarketDataPipelineRecord record : records) {
            if (record.key() == null
                || !instrumentKeys.contains(record.key())
                || !record.key().equals(record.instrumentKey())
                || record.payload() == null
                || !record.payload().isObject()
                || record.payload().isEmpty()) {
                throw new IllegalStateException(
                    "Provider returned an invalid quote for a targeted canonical key."
                );
            }
            returnedKeys.add(record.instrumentKey());
        }
        if (!returnedKeys.equals(expectedKeys)) {
            throw new IllegalStateException(
                "Provider did not return exactly one quote for every targeted instrument."
            );
        }

        assertCurrentQuoteCatalogLastSucceededAt(catalogLastSucceededAt);
        assertQuoteCheckpointUnchanged(sourceName, quoteCheckpoint);
        int changed = store.upsert(dataset, sourceName, records);
        saveTargetedQuoteCheckpoint(
            quoteCheckpoint,
            previouslyTargetedKeys,
            instrumentKeys
        );
        return changed;
    }

    private List<String> validateTargetedQuoteKeys(List<String> instrumentKeys) {
        if (instrumentKeys == null
            || instrumentKeys.isEmpty()
            || instrumentKeys.size() > MAX_TARGETED_QUOTE_INSTRUMENTS) {
            throw new IllegalArgumentException(
                "Targeted quote refresh requires between 1 and "
                    + MAX_TARGETED_QUOTE_INSTRUMENTS + " instrument keys."
            );
        }
        Set<String> uniqueKeys = new java.util.HashSet<>();
        for (String instrumentKey : instrumentKeys) {
            if (!isCanonicalInstrumentKey(instrumentKey) || !uniqueKeys.add(instrumentKey)) {
                throw new IllegalArgumentException(
                    "Targeted quote keys must be valid and unique canonical instrument keys."
                );
            }
        }
        return uniqueKeys.stream().sorted().toList();
    }

    private QuoteCheckpointSnapshot requireCompletedQuoteCheckpoint(String sourceName) {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        JsonNode checkpoint = store.loadCheckpoint(sourceName, dataset);
        String status = store.loadCheckpointStatus(sourceName, dataset);
        String sourceVersion = store.loadCheckpointSourceVersion(sourceName, dataset);
        if (!"SUCCEEDED".equals(status)
            || checkpoint == null
            || checkpoint.path("running").asBoolean()) {
            throw new IllegalStateException(
                "Targeted quote refresh requires a completed full-universe quote checkpoint."
            );
        }
        try {
            String completedAtValue = checkpoint.path("completed_at").asText();
            Instant completedAt = Instant.parse(completedAtValue);
            Instant sourceVersionAt = Instant.parse(sourceVersion);
            Duration difference = Duration.between(completedAt, sourceVersionAt);
            if (difference.isNegative()) {
                difference = difference.negated();
            }
            if (difference.compareTo(Duration.ofSeconds(1)) > 0) {
                throw new IllegalStateException(
                    "The full-universe quote checkpoint source version is inconsistent."
                );
            }
            return new QuoteCheckpointSnapshot(
                completedAtValue,
                completedAt,
                sourceVersion
            );
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalStateException stateFailure) {
                throw stateFailure;
            }
            throw new IllegalStateException(
                "The full-universe quote checkpoint is invalid.",
                failure
            );
        }
    }

    private Set<String> loadTargetedQuoteKeys(QuoteCheckpointSnapshot quoteCheckpoint) {
        String checkpointSource = MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE;
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.EQUITY_QUOTES;
        JsonNode checkpoint = store.loadCheckpoint(checkpointSource, dataset);
        if (checkpoint == null) {
            return Set.of();
        }
        String status = store.loadCheckpointStatus(checkpointSource, dataset);
        if ("RUNNING".equals(status) || checkpoint.path("running").asBoolean()) {
            throw new IllegalStateException(
                "A targeted quote checkpoint is still running."
            );
        }
        if (!"SUCCEEDED".equals(status)) {
            return Set.of();
        }

        try {
            Instant targetedCompletedAt =
                Instant.parse(checkpoint.path("completed_at").asText());
            if (targetedCompletedAt.isAfter(clock.instant().plusSeconds(1))) {
                throw new IllegalStateException(
                    "The targeted quote checkpoint is from the future."
                );
            }
            if (targetedCompletedAt.isBefore(quoteCheckpoint.completedAt().minusSeconds(1))) {
                return Set.of();
            }
            String targetedSourceVersion =
                store.loadCheckpointSourceVersion(checkpointSource, dataset);
            if (!quoteCheckpoint.sourceVersion().equals(targetedSourceVersion)
                || !quoteCheckpoint.sourceVersion().equals(
                    checkpoint.path("base_source_version").asText()
                )
                || !quoteCheckpoint.completedAtValue().equals(
                    checkpoint.path("base_quote_completed_at").asText()
                )) {
                throw new IllegalStateException(
                    "The targeted quote checkpoint does not match the full quote checkpoint."
                );
            }
            JsonNode keys = checkpoint.path("instrument_keys");
            if (!keys.isArray() || keys.isEmpty()) {
                throw new IllegalStateException(
                    "The targeted quote checkpoint has no instrument keys."
                );
            }
            Set<String> instrumentKeys = new java.util.HashSet<>();
            for (JsonNode key : keys) {
                String instrumentKey = key.asText(null);
                if (!isCanonicalInstrumentKey(instrumentKey)
                    || !instrumentKeys.add(instrumentKey)) {
                    throw new IllegalStateException(
                        "The targeted quote checkpoint contains invalid instrument keys."
                    );
                }
            }
            return Set.copyOf(instrumentKeys);
        } catch (RuntimeException failure) {
            if (failure instanceof IllegalStateException stateFailure) {
                throw stateFailure;
            }
            throw new IllegalStateException(
                "The targeted quote checkpoint is invalid.",
                failure
            );
        }
    }

    private void assertQuoteCheckpointUnchanged(
        String sourceName,
        QuoteCheckpointSnapshot expected
    ) {
        QuoteCheckpointSnapshot current = requireCompletedQuoteCheckpoint(sourceName);
        if (!expected.completedAtValue().equals(current.completedAtValue())
            || !expected.sourceVersion().equals(current.sourceVersion())) {
            throw new IllegalStateException(
                "The full-universe quote checkpoint changed during targeted refresh."
            );
        }
    }

    private void saveTargetedQuoteCheckpoint(
        QuoteCheckpointSnapshot quoteCheckpoint,
        Set<String> previouslyTargetedKeys,
        List<String> instrumentKeys
    ) {
        Set<String> allTargetedKeys = new java.util.TreeSet<>(previouslyTargetedKeys);
        allTargetedKeys.addAll(instrumentKeys);
        ObjectNode checkpoint = objectMapper.createObjectNode();
        checkpoint.put("running", false);
        checkpoint.put("completed_at", clock.instant().toString());
        checkpoint.put("base_quote_completed_at", quoteCheckpoint.completedAtValue());
        checkpoint.put("base_source_version", quoteCheckpoint.sourceVersion());
        ArrayNode keys = checkpoint.putArray("instrument_keys");
        allTargetedKeys.forEach(keys::add);
        store.saveCheckpoint(
            MarketDataPipelineStore.TARGETED_EQUITY_QUOTES_SOURCE,
            MarketDataPipelineDataset.EQUITY_QUOTES,
            "SUCCEEDED",
            checkpoint,
            quoteCheckpoint.sourceVersion(),
            null
        );
    }

    private int execute(String jobKey, boolean forceRefresh) {
        if (datasetForJob(jobKey) == MarketDataPipelineDataset.RESEARCH_ENRICHMENT) {
            return withSharedEnrichmentLease(
                () -> executeWithoutEnrichmentLease(jobKey, forceRefresh)
            );
        }
        return executeWithoutEnrichmentLease(jobKey, forceRefresh);
    }

    private int executeWithoutEnrichmentLease(String jobKey, boolean forceRefresh) {
        MarketDataPipelineDataset dataset = datasetForJob(jobKey);
        Set<String> checkpointSources = sourcesForJob(jobKey, dataset);
        if (checkpointSources.isEmpty()
            || checkpointSources.stream().anyMatch(
                sourceName -> !source.supports(dataset, sourceName)
            )) {
            throw new IllegalStateException(
                "No configured provider adapter supports " + dataset.name() + "."
            );
        }
        if (!forceRefresh && isFresh(dataset, checkpointSources)) {
            return 0;
        }
        String sourceName = source.sourceName(dataset);
        String checkpointSourceVersion = null;
        try {
            int changed = switch (dataset) {
                case INSTRUMENT_CATALOG, MACRO_CONTEXT -> {
                    store.saveCheckpoint(
                        sourceName, dataset, "RUNNING", checkpoint(true, ""), null, null
                    );
                    List<MarketDataPipelineRecord> records = source.fetch(
                        dataset, List.of(), null, null
                    );
                    if (records.isEmpty()) {
                        throw new IllegalStateException(
                            "Provider returned an empty " + dataset.name() + " dataset."
                        );
                    }
                    if (dataset == MarketDataPipelineDataset.INSTRUMENT_CATALOG) {
                        checkpointSourceVersion = catalogSourceVersion(records);
                    }
                    yield upsertRecords(dataset, sourceName, records);
                }
                case EQUITY_HISTORY -> syncHistory(sourceName, dataset);
                case EQUITY_QUOTES, EQUITY_FUNDAMENTALS, RESEARCH_ENRICHMENT ->
                    syncInstrumentDataset(dataset, checkpointSources);
            };
            if (dataset == MarketDataPipelineDataset.INSTRUMENT_CATALOG) {
                store.clearYahooMappingUnavailableMarkers();
                store.clearInsufficientHistoryMarkers();
            }
            for (String checkpointSource : checkpointSources) {
                ObjectNode completed = completedCheckpoint();
                String completedAt = completed.path("completed_at").asText();
                store.saveCheckpoint(
                    checkpointSource,
                    dataset,
                    "SUCCEEDED",
                    completed,
                    checkpointSourceVersion == null
                        ? completedAt
                        : checkpointSourceVersion,
                    null
                );
            }
            return changed;
        } catch (RuntimeException failure) {
            for (String checkpointSource : checkpointSources) {
                try {
                    JsonNode prior = store.loadCheckpoint(checkpointSource, dataset);
                    ObjectNode failedCheckpoint = prior != null && prior.isObject()
                        ? ((ObjectNode) prior).deepCopy()
                        : checkpoint(true, "");
                    failedCheckpoint.put("running", true);
                    failedCheckpoint.put("checkpoint_updated_at", clock.instant().toString());
                    store.saveCheckpoint(
                        checkpointSource,
                        dataset,
                        "FAILED",
                        failedCheckpoint,
                        null,
                        null
                    );
                } catch (RuntimeException checkpointFailure) {
                    failure.addSuppressed(checkpointFailure);
                }
            }
            throw failure;
        }
    }

    private String catalogSourceVersion(List<MarketDataPipelineRecord> records) {
        Set<String> versions = records.stream()
            .map(MarketDataPipelineRecord::sourceVersion)
            .filter(version -> version != null && !version.isBlank())
            .collect(java.util.stream.Collectors.toSet());
        return versions.size() == 1 ? versions.iterator().next() : null;
    }

    public boolean supports(String jobKey) {
        try {
            MarketDataPipelineDataset dataset = datasetForJob(jobKey);
            Set<String> sources = sourcesForJob(jobKey, dataset);
            return !sources.isEmpty()
                && sources.stream().allMatch(
                    sourceName -> source.supports(dataset, sourceName)
                );
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    public PriorityStage3RefreshResult refreshPriorityEnrichment(
        List<String> selectedInstrumentKeys,
        String publicationId,
        String idempotencyKey
    ) {
        if (publicationId == null || publicationId.isBlank()
            || idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                "Priority enrichment requires publication and idempotency identifiers."
            );
        }
        List<String> keys = selectedInstrumentKeys == null
            ? List.of()
            : List.copyOf(selectedInstrumentKeys);
        if (keys.stream().anyMatch(key -> key == null || key.isBlank())
            || new java.util.HashSet<>(keys).size() != keys.size()) {
            throw new IllegalArgumentException(
                "Priority enrichment instrument keys must be non-empty and unique."
            );
        }
        return withSharedEnrichmentLease(
            () -> refreshPriorityEnrichmentUnderLease(keys, publicationId, idempotencyKey)
        );
    }

    public void completePriorityPublication(String idempotencyKey) {
        JsonNode saved = store.loadCheckpoint(
            PRIORITY_CHECKPOINT_SOURCE,
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT
        );
        if (saved == null || !saved.path("publication_pending").asBoolean()) {
            return;
        }
        ObjectNode completed = saved.isObject()
            ? ((ObjectNode) saved).deepCopy()
            : objectMapper.createObjectNode();
        completed.put("publication_pending", false);
        completed.put("running", false);
        completed.put("idempotency_key", idempotencyKey);
        completed.put("completed_at", clock.instant().toString());
        String status = completed.path("failures").asInt() == 0 ? "SUCCEEDED" : "FAILED";
        store.saveCheckpoint(
            PRIORITY_CHECKPOINT_SOURCE,
            MarketDataPipelineDataset.RESEARCH_ENRICHMENT,
            status,
            completed,
            status.equals("SUCCEEDED") ? "PRIORITY_STAGE3_V1" : null,
            null
        );
    }

    private PriorityStage3RefreshResult refreshPriorityEnrichmentUnderLease(
        List<String> keys,
        String publicationId,
        String idempotencyKey
    ) {
        MarketDataPipelineDataset dataset = MarketDataPipelineDataset.RESEARCH_ENRICHMENT;
        JsonNode prior = store.loadCheckpoint(PRIORITY_CHECKPOINT_SOURCE, dataset);
        boolean publicationPending = prior != null
            && prior.path("publication_pending").asBoolean();
        int due = 0;
        int refreshed = 0;
        int failures = 0;
        ObjectNode checkpoint = priorityCheckpoint(
            publicationId, idempotencyKey, keys.size(), due, refreshed, failures,
            publicationPending, true
        );
        store.saveCheckpoint(
            PRIORITY_CHECKPOINT_SOURCE, dataset, "RUNNING", checkpoint, null, null
        );
        try {
            List<MarketDataInstrument> instruments = store.loadInstrumentsByKeys(keys);
            Set<String> loadedKeys = instruments.stream()
                .map(MarketDataInstrument::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            if (!loadedKeys.equals(new java.util.HashSet<>(keys))) {
                throw new IllegalStateException(
                    "The active publication references instruments missing from the catalog."
                );
            }

            List<String> sources = List.of("UPSTOX_OPTIONS", "YAHOO_QUERY");
            for (String enrichmentSource : sources) {
                if (!source.supports(dataset, enrichmentSource)) {
                    throw new IllegalStateException(
                        "No configured adapter supports priority enrichment source "
                            + enrichmentSource + "."
                    );
                }
                Set<String> freshKeys = store.loadFreshEnrichmentKeys(
                    enrichmentSource, keys, clock.instant()
                );
                List<MarketDataInstrument> pending = instruments.stream()
                    .filter(instrument -> !freshKeys.contains(instrument.instrumentKey()))
                    .filter(instrument -> !isConfirmedMarketClosed(instrument))
                    .toList();
                due += pending.size();
                List<MarketDataPipelineRecord> pendingWrites = new ArrayList<>();
                for (MarketDataInstrument instrument : pending) {
                    List<MarketDataPipelineRecord> records;
                    RuntimeException providerFailure = null;
                    try {
                        records = source.fetchSource(
                            dataset, enrichmentSource, List.of(instrument), null, null
                        );
                    } catch (MarketDataPartialFetchException partialFailure) {
                        records = partialFailure.completedRecords();
                        providerFailure = partialFailure;
                    } catch (RuntimeException failure) {
                        records = List.of();
                        providerFailure = failure;
                    }
                    validatePartialBatch(
                        dataset, List.of(instrument), records, enrichmentSource
                    );
                    if (!records.isEmpty()) {
                        pendingWrites.addAll(records);
                    } else if (providerFailure == null) {
                        providerFailure = new IllegalStateException(
                            "Provider returned no enrichment for "
                                + instrument.instrumentKey() + "."
                        );
                    }
                    if (providerFailure != null) {
                        failures++;
                    }
                    checkpoint = priorityCheckpoint(
                        publicationId, idempotencyKey, keys.size(), due, refreshed,
                        failures, publicationPending, true
                    );
                    checkpoint.put("last_source", enrichmentSource);
                    checkpoint.put("last_instrument_key", instrument.instrumentKey());
                    store.saveCheckpoint(
                        PRIORITY_CHECKPOINT_SOURCE,
                        dataset,
                        "RUNNING",
                        checkpoint,
                        null,
                        null
                    );
                    if (pendingWrites.size() >= PRIORITY_ENRICHMENT_WRITE_BATCH_SIZE) {
                        publicationPending = true;
                        checkpoint = priorityCheckpoint(
                            publicationId, idempotencyKey, keys.size(), due, refreshed,
                            failures, publicationPending, true
                        );
                        store.saveCheckpoint(
                            PRIORITY_CHECKPOINT_SOURCE,
                            dataset,
                            "RUNNING",
                            checkpoint,
                            null,
                            null
                        );
                        int changed = store.upsert(dataset, enrichmentSource, pendingWrites);
                        refreshed += changed;
                        pendingWrites.clear();
                        checkpoint = priorityCheckpoint(
                            publicationId, idempotencyKey, keys.size(), due, refreshed,
                            failures, publicationPending, true
                        );
                        store.saveCheckpoint(
                            PRIORITY_CHECKPOINT_SOURCE,
                            dataset,
                            "RUNNING",
                            checkpoint,
                            null,
                            null
                        );
                    }
                }
                if (!pendingWrites.isEmpty()) {
                    publicationPending = true;
                    checkpoint = priorityCheckpoint(
                        publicationId, idempotencyKey, keys.size(), due, refreshed,
                        failures, publicationPending, true
                    );
                    store.saveCheckpoint(
                        PRIORITY_CHECKPOINT_SOURCE,
                        dataset,
                        "RUNNING",
                        checkpoint,
                        null,
                        null
                    );
                    int changed = store.upsert(dataset, enrichmentSource, pendingWrites);
                    refreshed += changed;
                    checkpoint = priorityCheckpoint(
                        publicationId, idempotencyKey, keys.size(), due, refreshed,
                        failures, publicationPending, true
                    );
                    store.saveCheckpoint(
                        PRIORITY_CHECKPOINT_SOURCE,
                        dataset,
                        "RUNNING",
                        checkpoint,
                        null,
                        null
                    );
                }
            }
            checkpoint = priorityCheckpoint(
                publicationId, idempotencyKey, keys.size(), due, refreshed,
                failures, publicationPending, false
            );
            checkpoint.put("completed_at", clock.instant().toString());
            store.saveCheckpoint(
                PRIORITY_CHECKPOINT_SOURCE,
                dataset,
                failures == 0 ? "SUCCEEDED" : "FAILED",
                checkpoint,
                failures == 0 ? "PRIORITY_STAGE3_V1" : null,
                null
            );
            return new PriorityStage3RefreshResult(
                keys.size(), due, refreshed, failures, publicationPending
            );
        } catch (RuntimeException failure) {
            checkpoint = priorityCheckpoint(
                publicationId, idempotencyKey, keys.size(), due, refreshed,
                Math.max(failures, 1), publicationPending, false
            );
            checkpoint.put("completed_at", clock.instant().toString());
            try {
                store.saveCheckpoint(
                    PRIORITY_CHECKPOINT_SOURCE,
                    dataset,
                    "FAILED",
                    checkpoint,
                    null,
                    null
                );
            } catch (RuntimeException checkpointFailure) {
                failure.addSuppressed(checkpointFailure);
            }
            throw failure;
        }
    }

    private ObjectNode priorityCheckpoint(
        String publicationId,
        String idempotencyKey,
        int selected,
        int due,
        int refreshed,
        int failures,
        boolean publicationPending,
        boolean running
    ) {
        ObjectNode value = objectMapper.createObjectNode();
        value.put("active_publication_id", publicationId);
        value.put("idempotency_key", idempotencyKey);
        value.put("selected", selected);
        value.put("due", due);
        value.put("refreshed", refreshed);
        value.put("failures", failures);
        value.put("publication_pending", publicationPending);
        value.put("running", running);
        return value;
    }

    private <T> T withSharedEnrichmentLease(Supplier<T> operation) {
        String owner = UUID.randomUUID().toString();
        DurableJobLease lease = DurableJobLease.tryAcquire(
            executionRepository,
            clock,
            SHARED_ENRICHMENT_LEASE,
            owner,
            Duration.ofHours(1),
            Duration.ofMinutes(5),
            Thread.currentThread()
        ).orElseThrow(() -> new RetryableMarketDataException(
            "Another full-universe or priority Stage 3 run is active.",
            null,
            Duration.ofSeconds(30)
        ));
        try (lease) {
            lease.assertOwned();
            T result = operation.get();
            lease.assertOwned();
            return result;
        }
    }

    private int syncInstrumentDataset(
        MarketDataPipelineDataset dataset,
        Set<String> sourceNames
    ) {
        int changed = 0;
        for (String sourceName : sourceNames) {
            changed += syncInstrumentDatasetSource(sourceName, dataset);
        }
        return changed;
    }

    private int syncInstrumentDatasetSource(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode savedCheckpoint = store.loadCheckpoint(sourceName, dataset);
        boolean resumable = isResumableCheckpoint(savedCheckpoint);
        String catalogLastSucceededAt = dataset == MarketDataPipelineDataset.EQUITY_QUOTES
            ? currentQuoteCatalogLastSucceededAt()
            : null;
        String cursor = resumable ? savedCheckpoint.path("cursor").asText("") : "";
        Set<String> completedKeys = resumable
            ? resumeCompletedKeys(savedCheckpoint)
            : new java.util.LinkedHashSet<>();
        if (catalogLastSucceededAt != null
            && resumable
            && hasInstrumentDatasetProgress(savedCheckpoint)
            && !catalogLastSucceededAt.equals(
                savedCheckpoint.path("catalog_last_succeeded_at").asText()
            )) {
            cursor = "";
            completedKeys.clear();
        }
        int changed = 0;
        boolean foundAny = false;
        store.saveCheckpoint(
            sourceName,
            dataset,
            "RUNNING",
            instrumentDatasetCheckpoint(
                true, cursor, completedKeys, catalogLastSucceededAt
            ),
            null,
            null
        );
        while (true) {
            int pageSize = dataset == MarketDataPipelineDataset.EQUITY_FUNDAMENTALS
                ? Math.min(instrumentBatchSize, 15)
                : dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
                    ? Math.min(instrumentBatchSize, 100)
                    : instrumentBatchSize;
            List<MarketDataInstrument> instruments = store.loadInstrumentsAfter(
                cursor,
                pageSize
            );
            if (instruments.isEmpty()) {
                if (catalogLastSucceededAt != null) {
                    assertCurrentQuoteCatalogLastSucceededAt(catalogLastSucceededAt);
                }
                if (!completedKeys.isEmpty()) {
                    throw new IllegalStateException(
                        "Pipeline checkpoint references an instrument page that no longer exists."
                    );
                }
                if (!foundAny && cursor.isEmpty()) {
                    throw new IllegalStateException(
                        "No active instruments are available for " + dataset.name() + "."
                    );
                }
                return changed;
            }
            if (catalogLastSucceededAt != null) {
                requireQuoteCatalogLastSucceededAt(instruments, catalogLastSucceededAt);
            }
            foundAny = true;
            Set<String> pageKeys = instruments.stream()
                .map(MarketDataInstrument::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            if (!pageKeys.containsAll(completedKeys)) {
                throw new IllegalStateException(
                    "Pipeline checkpoint contains an instrument outside its active page."
                );
            }
            List<MarketDataInstrument> pending = instruments.stream()
                .filter(instrument -> !completedKeys.contains(instrument.instrumentKey()))
                .toList();
            if (dataset == MarketDataPipelineDataset.EQUITY_QUOTES) {
                List<String> closedKeys = pending.stream()
                    .filter(this::isConfirmedMarketClosed)
                    .map(MarketDataInstrument::instrumentKey)
                    .toList();
                completedKeys.addAll(closedKeys);
                pending = pending.stream()
                    .filter(instrument -> !closedKeys.contains(instrument.instrumentKey()))
                    .toList();
            }
            if (pending.isEmpty()) {
                cursor = instruments.get(instruments.size() - 1).instrumentKey();
                completedKeys.clear();
                store.saveCheckpoint(
                    sourceName,
                    dataset,
                    "RUNNING",
                    instrumentDatasetCheckpoint(
                        true, cursor, completedKeys, catalogLastSucceededAt
                    ),
                    null,
                    null
                );
                continue;
            }

            List<MarketDataPipelineRecord> records = List.of();
            MarketDataPartialFetchException partialFailure = null;
            List<String> unavailableMappings = List.of();
            try {
                records = dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
                    ? source.fetchSource(dataset, sourceName, pending, null, null)
                    : source.fetch(dataset, pending, null, null);
            } catch (MarketDataPartialFetchException failure) {
                records = failure.completedRecords();
                partialFailure = failure;
            } catch (YahooMappingUnavailableException failure) {
                records = failure.completedRecords();
                unavailableMappings = failure.instrumentKeys();
            } catch (ProviderMappingUnavailableException failure) {
                records = failure.completedRecords();
                unavailableMappings = failure.instrumentKeys();
            }
            validatePartialBatch(dataset, pending, records, sourceName);
            if (!records.isEmpty()) {
                if (catalogLastSucceededAt != null) {
                    assertCurrentQuoteCatalogLastSucceededAt(catalogLastSucceededAt);
                }
                changed += store.upsert(dataset, sourceName, records);
                records.stream()
                    .map(MarketDataPipelineRecord::instrumentKey)
                    .forEach(completedKeys::add);
            }
            for (String instrumentKey : unavailableMappings) {
                if (dataset == MarketDataPipelineDataset.EQUITY_QUOTES) {
                    store.markProviderMappingUnavailable(instrumentKey);
                } else {
                    store.markYahooMappingUnavailable(
                        instrumentKey,
                        "MISSING_AUTHORITATIVE_TICKER",
                        null
                    );
                }
                completedKeys.add(instrumentKey);
            }
            Set<String> pendingKeys = pending.stream()
                .map(MarketDataInstrument::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            Set<String> completedInResponse = records.stream()
                .map(MarketDataPipelineRecord::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            pendingKeys.removeAll(completedInResponse);
            pendingKeys.removeAll(unavailableMappings);
            if (partialFailure != null
                && !pendingKeys.contains(partialFailure.failedInstrumentKey())) {
                throw new IllegalStateException(
                    "Provider partial-failure metadata does not identify an outstanding instrument."
                );
            }
            if (partialFailure != null || !pendingKeys.isEmpty()) {
                store.saveCheckpoint(
                    sourceName,
                    dataset,
                    "RUNNING",
                    instrumentDatasetCheckpoint(
                        true, cursor, completedKeys, catalogLastSucceededAt
                    ),
                    null,
                    null
                );
                if (partialFailure != null) {
                    throw partialFailure;
                }
                throw new RetryableMarketDataException(
                    "Provider returned " + records.size() + " of " + pending.size()
                        + " records; response omitted instruments from "
                        + dataset.name() + ".",
                    null,
                    Duration.ofSeconds(1)
                );
            }
            if (catalogLastSucceededAt != null) {
                assertCurrentQuoteCatalogLastSucceededAt(catalogLastSucceededAt);
            }
            cursor = instruments.get(instruments.size() - 1).instrumentKey();
            completedKeys.clear();
            store.saveCheckpoint(
                sourceName,
                dataset,
                "RUNNING",
                instrumentDatasetCheckpoint(
                    true, cursor, completedKeys, catalogLastSucceededAt
                ),
                null,
                null
            );
        }
    }

    private String currentQuoteCatalogLastSucceededAt() {
        List<MarketDataInstrument> firstActiveInstrument =
            store.loadInstrumentsAfter("", 1);
        if (firstActiveInstrument.isEmpty()) {
            throw new IllegalStateException(
                "No active instruments are available for EQUITY_QUOTES."
            );
        }
        return quoteCatalogLastSucceededAt(firstActiveInstrument.get(0));
    }

    private String quoteCatalogLastSucceededAt(MarketDataInstrument instrument) {
        if (instrument.instrumentCatalogStatus() == null
            || !"SUCCEEDED".equalsIgnoreCase(instrument.instrumentCatalogStatus())
            || instrument.instrumentCatalogLastSucceededAt() == null) {
            throw new IllegalStateException(
                "Quote synchronization requires a successfully completed instrument catalog."
            );
        }
        return instrument.instrumentCatalogLastSucceededAt().toString();
    }

    private void requireQuoteCatalogLastSucceededAt(
        List<MarketDataInstrument> instruments,
        String expectedLastSucceededAt
    ) {
        for (MarketDataInstrument instrument : instruments) {
            if (!expectedLastSucceededAt.equals(quoteCatalogLastSucceededAt(instrument))) {
                throw new IllegalStateException(
                    "The instrument catalog changed during quote synchronization."
                );
            }
        }
    }

    private void assertCurrentQuoteCatalogLastSucceededAt(String expectedLastSucceededAt) {
        if (!expectedLastSucceededAt.equals(currentQuoteCatalogLastSucceededAt())) {
            throw new IllegalStateException(
                "The instrument catalog changed during quote synchronization."
            );
        }
    }

    private ObjectNode instrumentDatasetCheckpoint(
        boolean running,
        String cursor,
        Set<String> completedKeys,
        String catalogLastSucceededAt
    ) {
        ObjectNode value = checkpoint(running, cursor, completedKeys);
        if (catalogLastSucceededAt != null) {
            value.put("catalog_last_succeeded_at", catalogLastSucceededAt);
        }
        return value;
    }

    private boolean hasInstrumentDatasetProgress(JsonNode checkpoint) {
        return !checkpoint.path("cursor").asText("").isBlank()
            || (checkpoint.path("completed_keys").isArray()
                && !checkpoint.path("completed_keys").isEmpty());
    }

    private void validatePartialBatch(
        MarketDataPipelineDataset dataset,
        List<MarketDataInstrument> instruments,
        List<MarketDataPipelineRecord> records,
        String requiredSource
    ) {
        if (records == null) {
            throw new IllegalStateException(
                "Provider returned a null result for " + dataset.name() + "."
            );
        }
        Set<String> expected = instruments.stream()
            .map(MarketDataInstrument::instrumentKey)
            .collect(java.util.stream.Collectors.toSet());
        Set<String> observed = new java.util.HashSet<>();
        for (MarketDataPipelineRecord record : records) {
            if (record == null) {
                throw new IllegalStateException(
                    "Provider returned a null record for " + dataset.name() + "."
                );
            }
            String recordSource = record.sourceOverride() == null
                ? source.sourceName(dataset)
                : record.sourceOverride();
            if (record.instrumentKey() == null
                || !expected.contains(record.instrumentKey())
                || !requiredSource.equals(recordSource)
                || !observed.add(record.instrumentKey())) {
                throw new IllegalStateException(
                    "Provider returned an unexpected or duplicate instrument for "
                        + dataset.name() + "."
                );
            }
        }
    }

    public HistoryBackfillDryRun dryRunHistoryBackfill(
        LocalDate fromDate,
        LocalDate toDate,
        List<String> instrumentKeys
    ) {
        HistoryBackfillPlan plan = prepareHistoryBackfill(fromDate, toDate, instrumentKeys);
        int nextIndex = nextHistoryBackfillIndex(plan);
        int remaining = plan.instruments().size() - nextIndex;
        return new HistoryBackfillDryRun(
            fromDate,
            toDate,
            plan.instruments().size(),
            remaining,
            remaining,
            HISTORY_BACKFILL_WRITE_BATCH_SIZE,
            batchesFor(remaining, HISTORY_BACKFILL_WRITE_BATCH_SIZE),
            HISTORY_BACKFILL_MAX_REQUESTS_PER_INVOCATION,
            batchesFor(remaining, HISTORY_BACKFILL_MAX_REQUESTS_PER_INVOCATION),
            plan.checkpointIdentity(),
            plan.checkpointStatus(),
            plan.cursor()
        );
    }

    public HistoryBackfillExecution executeHistoryBackfill(
        LocalDate fromDate,
        LocalDate toDate,
        List<String> instrumentKeys
    ) {
        HistoryBackfillPlan plan = prepareHistoryBackfill(fromDate, toDate, instrumentKeys);
        if ("SUCCEEDED".equals(plan.checkpointStatus())) {
            return new HistoryBackfillExecution(
                true,
                plan.instruments().size(),
                0,
                0,
                0,
                0,
                0,
                plan.checkpointIdentity(),
                plan.cursor()
            );
        }

        store.invalidateHistoryAttestation();
        int nextIndex = nextHistoryBackfillIndex(plan);
        int endIndex = Math.min(
            plan.instruments().size(),
            nextIndex + HISTORY_BACKFILL_MAX_REQUESTS_PER_INVOCATION
        );
        int requestsThisInvocation = 0;
        int emptyResponsesThisInvocation = 0;
        int candlesAddedThisInvocation = 0;
        int rowsWrittenThisInvocation = 0;
        int completedRequests = plan.completedProviderRequests();
        int emptyResponses = plan.emptyResponses();
        int candlesAdded = plan.candlesAdded();
        int rowsWritten = plan.rowsWritten();
        String cursor = plan.cursor();

        store.saveCheckpoint(
            plan.checkpointSource(),
            MarketDataPipelineDataset.EQUITY_HISTORY,
            "RUNNING",
            historyBackfillCheckpoint(
                plan,
                "RUNNING",
                cursor,
                completedRequests,
                emptyResponses,
                candlesAdded,
                rowsWritten,
                false
            ),
            null,
            null
        );

        try {
            for (int batchStart = nextIndex;
                batchStart < endIndex;
                batchStart += HISTORY_BACKFILL_WRITE_BATCH_SIZE) {
                int batchEnd = Math.min(
                    endIndex,
                    batchStart + HISTORY_BACKFILL_WRITE_BATCH_SIZE
                );
                List<MarketDataInstrument> batch =
                    plan.instruments().subList(batchStart, batchEnd);
                List<String> batchKeys = batch.stream()
                    .map(MarketDataInstrument::instrumentKey)
                    .toList();
                Map<String, JsonNode> previousHistories =
                    store.loadHistories("UPSTOX", batchKeys);
                List<MarketDataPipelineRecord> pendingWrites = new ArrayList<>();
                int batchEmptyResponses = 0;
                int batchCandlesAdded = 0;

                for (MarketDataInstrument instrument : batch) {
                    requestsThisInvocation++;
                    JsonNode previous = previousHistories.get(instrument.instrumentKey());
                    List<MarketDataPipelineRecord> fetched;
                    try {
                        fetched = source.fetchDailyHistoryV3Once(
                            List.of(instrument),
                            plan.fromDate(),
                            plan.toDate()
                        );
                    } catch (NoHistoryAvailableException noHistory) {
                        if (!instrument.instrumentKey().equals(noHistory.instrumentKey())) {
                            throw new IllegalStateException(
                                "V3 history response did not match the selected instrument."
                            );
                        }
                        if (previous == null
                            || (previous.isArray() && previous.isEmpty())) {
                            store.markNoHistoryAvailable(instrument.instrumentKey(), 0);
                        }
                        batchEmptyResponses++;
                        continue;
                    }
                    if (fetched.size() != 1
                        || !instrument.instrumentKey().equals(
                            fetched.get(0).instrumentKey()
                        )) {
                        throw new IllegalStateException(
                            "Upstox V3 returned an incomplete backfill result for "
                                + instrument.instrumentKey() + "."
                        );
                    }

                    MarketDataPipelineRecord update = fetched.get(0);
                    EquityCandleHistory.requireValidDates(previous, "UPSTOX");
                    EquityCandleHistory.requireValidDates(
                        update.payload(),
                        "UPSTOX V3 backfill"
                    );
                    ArrayNode requestedCandles = candlesWithinRange(
                        update.payload(),
                        plan.fromDate(),
                        plan.toDate()
                    );
                    ArrayNode additions = EquityCandleHistory.onlyDatesNotIn(
                        objectMapper,
                        requestedCandles,
                        previous
                    );
                    if (additions.isEmpty()) {
                        continue;
                    }
                    ArrayNode merged = EquityCandleHistory.mergeByTradeDate(
                        objectMapper,
                        previous,
                        additions
                    );
                    batchCandlesAdded += additions.size();
                    pendingWrites.add(new MarketDataPipelineRecord(
                        update.key(),
                        update.instrumentKey(),
                        update.ticker(),
                        update.exchange(),
                        update.mic(),
                        merged,
                        update.observedAt(),
                        update.expiresAt(),
                        update.sourceVersion()
                    ));
                }

                int batchRowsWritten = pendingWrites.isEmpty()
                    ? 0
                    : store.upsert(
                        MarketDataPipelineDataset.EQUITY_HISTORY,
                        "UPSTOX",
                        pendingWrites
                    );
                cursor = batch.get(batch.size() - 1).instrumentKey();
                completedRequests += batch.size();
                emptyResponses += batchEmptyResponses;
                candlesAdded += batchCandlesAdded;
                rowsWritten += batchRowsWritten;
                emptyResponsesThisInvocation += batchEmptyResponses;
                candlesAddedThisInvocation += batchCandlesAdded;
                rowsWrittenThisInvocation += batchRowsWritten;
                store.saveCheckpoint(
                    plan.checkpointSource(),
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    "RUNNING",
                    historyBackfillCheckpoint(
                        plan,
                        "RUNNING",
                        cursor,
                        completedRequests,
                        emptyResponses,
                        candlesAdded,
                        rowsWritten,
                        false
                    ),
                    null,
                    null
                );
            }
        } catch (RuntimeException failure) {
            try {
                store.saveCheckpoint(
                    plan.checkpointSource(),
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    "FAILED",
                    historyBackfillCheckpoint(
                        plan,
                        "FAILED",
                        cursor,
                        completedRequests,
                        emptyResponses,
                        candlesAdded,
                        rowsWritten,
                        false
                    ),
                    null,
                    null
                );
            } catch (RuntimeException checkpointFailure) {
                failure.addSuppressed(checkpointFailure);
            }
            throw failure;
        }

        boolean complete = endIndex >= plan.instruments().size();
        store.saveCheckpoint(
            plan.checkpointSource(),
            MarketDataPipelineDataset.EQUITY_HISTORY,
            complete ? "SUCCEEDED" : "RUNNING",
            historyBackfillCheckpoint(
                plan,
                complete ? "SUCCEEDED" : "RUNNING",
                cursor,
                completedRequests,
                emptyResponses,
                candlesAdded,
                rowsWritten,
                complete
            ),
            complete ? clock.instant().toString() : null,
            null
        );
        int remaining = plan.instruments().size() - endIndex;
        return new HistoryBackfillExecution(
            complete,
            plan.instruments().size(),
            requestsThisInvocation,
            emptyResponsesThisInvocation,
            candlesAddedThisInvocation,
            rowsWrittenThisInvocation,
            remaining,
            plan.checkpointIdentity(),
            cursor
        );
    }

    private HistoryBackfillPlan prepareHistoryBackfill(
        LocalDate fromDate,
        LocalDate toDate,
        List<String> instrumentKeys
    ) {
        source.validateDailyHistoryV3Range(fromDate, toDate);
        if (instrumentKeys == null || instrumentKeys.isEmpty()
            || instrumentKeys.size() > HISTORY_BACKFILL_MAX_SELECTED_INSTRUMENTS) {
            throw new IllegalArgumentException(
                "Select between 1 and "
                    + HISTORY_BACKFILL_MAX_SELECTED_INSTRUMENTS
                    + " canonical instruments for a history backfill."
            );
        }
        if (instrumentKeys.stream().anyMatch(key -> key == null
            || !key.matches("(NSE_EQ|BSE_EQ)\\|.+"))) {
            throw new IllegalArgumentException(
                "History backfill accepts canonical NSE_EQ or BSE_EQ instrument keys only."
            );
        }
        Set<String> requestedKeys = Set.copyOf(instrumentKeys);
        if (requestedKeys.size() != instrumentKeys.size()) {
            throw new IllegalArgumentException(
                "History backfill instrument keys must not contain duplicates."
            );
        }

        List<MarketDataInstrument> selected = store
            .loadActiveCanonicalInstrumentsByKeys(instrumentKeys)
            .stream()
            .sorted(java.util.Comparator.comparing(MarketDataInstrument::instrumentKey))
            .toList();
        Set<String> loadedKeys = selected.stream()
            .map(MarketDataInstrument::instrumentKey)
            .collect(java.util.stream.Collectors.toSet());
        if (selected.size() != requestedKeys.size() || !loadedKeys.equals(requestedKeys)) {
            throw new IllegalArgumentException(
                "Every selected key must identify an active canonical Upstox instrument."
            );
        }

        StringBuilder fingerprintInput = new StringBuilder();
        for (MarketDataInstrument instrument : selected) {
            String providerKey = source.resolveDailyHistoryV3InstrumentKey(instrument);
            if (!instrument.instrumentKey().equals(providerKey)) {
                throw new IllegalArgumentException(
                    "Selected canonical key does not match its Upstox provider key: "
                        + instrument.instrumentKey() + "."
                );
            }
            fingerprintInput.append(instrument.instrumentKey())
                .append('\u0000')
                .append(providerKey)
                .append('\n');
        }
        String selectionFingerprint = sha256(fingerprintInput.toString());
        String checkpointIdentity = HISTORY_BACKFILL_CHECKPOINT_PREFIX + ":"
            + fromDate + ":" + toDate + ":" + selectionFingerprint;
        String checkpointSource = checkpointIdentity;
        JsonNode saved = store.loadCheckpoint(
            checkpointSource,
            MarketDataPipelineDataset.EQUITY_HISTORY
        );
        String status = saved == null
            ? "NOT_STARTED"
            : saved.path("backfill_status").asText("UNKNOWN");
        String cursor = saved == null ? "" : saved.path("cursor").asText("");
        int completedRequests = saved == null
            ? 0 : saved.path("provider_requests_completed").asInt(0);
        int emptyResponses = saved == null ? 0 : saved.path("empty_responses").asInt(0);
        int candlesAdded = saved == null ? 0 : saved.path("candles_added").asInt(0);
        int rowsWritten = saved == null ? 0 : saved.path("rows_written").asInt(0);
        if (saved != null) {
            if (!checkpointIdentity.equals(saved.path("checkpoint_identity").asText())
                || !fromDate.toString().equals(saved.path("from_date").asText())
                || !toDate.toString().equals(saved.path("to_date").asText())
                || !selectionFingerprint.equals(
                    saved.path("selection_fingerprint").asText()
                )) {
                throw new IllegalStateException(
                    "History backfill checkpoint does not match the requested selection."
                );
            }
            if (!Set.of("RUNNING", "FAILED", "SUCCEEDED").contains(status)) {
                throw new IllegalStateException(
                    "History backfill checkpoint has an unsupported status."
                );
            }
            if (!"SUCCEEDED".equals(status) && !saved.path("running").asBoolean()) {
                throw new IllegalStateException(
                    "Incomplete history backfill checkpoint is not resumable."
                );
            }
            if (!cursor.isEmpty()
                && selected.stream().noneMatch(
                    instrument -> cursor.equals(instrument.instrumentKey())
                )) {
                throw new IllegalStateException(
                    "History backfill checkpoint cursor is outside the selected instruments."
                );
            }
            int nextIndex = cursor.isEmpty()
                ? 0
                : selected.stream()
                    .map(MarketDataInstrument::instrumentKey)
                    .toList()
                    .indexOf(cursor) + 1;
            if (completedRequests < 0 || emptyResponses < 0 || candlesAdded < 0
                || rowsWritten < 0 || completedRequests != nextIndex
                || emptyResponses > completedRequests) {
                throw new IllegalStateException(
                    "History backfill checkpoint progress counters are inconsistent."
                );
            }
            if ("SUCCEEDED".equals(status)
                && (nextIndex != selected.size() || completedRequests != selected.size())) {
                throw new IllegalStateException(
                    "Completed history backfill checkpoint does not cover its selection."
                );
            }
        }
        return new HistoryBackfillPlan(
            fromDate,
            toDate,
            List.copyOf(selected),
            selectionFingerprint,
            checkpointIdentity,
            checkpointSource,
            status,
            cursor,
            completedRequests,
            emptyResponses,
            candlesAdded,
            rowsWritten
        );
    }

    private int nextHistoryBackfillIndex(HistoryBackfillPlan plan) {
        if (plan.cursor().isEmpty()) {
            return 0;
        }
        for (int index = 0; index < plan.instruments().size(); index++) {
            if (plan.cursor().equals(plan.instruments().get(index).instrumentKey())) {
                return index + 1;
            }
        }
        throw new IllegalStateException(
            "History backfill checkpoint cursor is not in the selected instrument set."
        );
    }

    private ObjectNode historyBackfillCheckpoint(
        HistoryBackfillPlan plan,
        String status,
        String cursor,
        int completedRequests,
        int emptyResponses,
        int candlesAdded,
        int rowsWritten,
        boolean complete
    ) {
        ObjectNode checkpoint = objectMapper.createObjectNode();
        checkpoint.put("backfill_status", status);
        checkpoint.put("running", !complete);
        checkpoint.put("cursor", cursor == null ? "" : cursor);
        checkpoint.put("from_date", plan.fromDate().toString());
        checkpoint.put("to_date", plan.toDate().toString());
        checkpoint.put("selection_fingerprint", plan.selectionFingerprint());
        checkpoint.put("checkpoint_identity", plan.checkpointIdentity());
        checkpoint.put("selected_instrument_count", plan.instruments().size());
        checkpoint.put("provider_requests_completed", completedRequests);
        checkpoint.put("empty_responses", emptyResponses);
        checkpoint.put("candles_added", candlesAdded);
        checkpoint.put("rows_written", rowsWritten);
        checkpoint.put("checkpoint_updated_at", clock.instant().toString());
        if (complete) {
            checkpoint.put("completed_at", clock.instant().toString());
        }
        return checkpoint;
    }

    private ArrayNode candlesWithinRange(
        JsonNode candles,
        LocalDate fromDate,
        LocalDate toDate
    ) {
        ArrayNode result = objectMapper.createArrayNode();
        for (JsonNode candle : candles) {
            LocalDate tradeDate = LocalDate.parse(candle.path("trade_date").asText());
            if (!tradeDate.isBefore(fromDate) && !tradeDate.isAfter(toDate)) {
                result.add(candle.deepCopy());
            }
        }
        return result;
    }

    private int batchesFor(int count, int batchSize) {
        return count == 0 ? 0 : (count + batchSize - 1) / batchSize;
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                "SHA-256 is required for history backfill checkpoint identity.",
                exception
            );
        }
    }

    private int syncHistory(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        store.invalidateHistoryAttestation();
        String cursor = resumeCursor(sourceName, dataset);
        LocalDate toDate = marketHours.latestCompletedTradingDate(clock.instant());
        int changed = 0;
        boolean foundAny = false;
        int historyPageSize = Math.min(
            Math.min(instrumentBatchSize, MAX_HISTORY_WRITE_BATCH_SIZE),
            historyWriteBatchSize
        );
        try {
            store.saveCheckpoint(
                sourceName, dataset, "RUNNING", checkpoint(true, cursor), null, null
            );
        } catch (RuntimeException failure) {
            logHistoryBatchFailure(
                "initialize-checkpoint",
                sourceName,
                cursor,
                cursor,
                null,
                null,
                null,
                0,
                failure
            );
            throw failure;
        }
        while (true) {
            List<MarketDataInstrument> instruments;
            try {
                instruments = store.loadCanonicalInstrumentsAfter(cursor, historyPageSize);
            } catch (RuntimeException failure) {
                logHistoryBatchFailure(
                    "load-instruments",
                    sourceName,
                    cursor,
                    cursor,
                    null,
                    null,
                    null,
                    0,
                    failure
                );
                throw failure;
            }
            if (instruments.isEmpty()) {
                if (!foundAny && cursor.isEmpty()) {
                    throw new IllegalStateException(
                        "No active instruments are available for daily history sync."
                    );
                }
                return changed;
            }
            foundAny = true;
            List<String> keys = instruments.stream()
                .map(MarketDataInstrument::instrumentKey)
                .toList();
            String firstInstrumentKey = keys.get(0);
            String lastInstrumentKey = keys.get(keys.size() - 1);
            Map<String, JsonNode> previous;
            try {
                previous = store.loadHistories(sourceName, keys);
            } catch (RuntimeException failure) {
                logHistoryBatchFailure(
                    "load-histories",
                    sourceName,
                    cursor,
                    cursor,
                    firstInstrumentKey,
                    lastInstrumentKey,
                    null,
                    keys.size(),
                    failure
                );
                throw failure;
            }
            List<MarketDataPipelineRecord> merged = new ArrayList<>();
            String processedCursor = cursor;
            String activeInstrumentKey = null;
            try {
                for (MarketDataInstrument instrument : instruments) {
                    activeInstrumentKey = instrument.instrumentKey();
                    if (hasUnavailableHistoryMarker(instrument)) {
                        processedCursor = instrument.instrumentKey();
                        continue;
                    }
                    JsonNode priorCandles = previous.get(instrument.instrumentKey());
                    LocalDate fromDate = priorCandles == null || priorCandles.isEmpty()
                        ? toDate.minusDays(HISTORY_LOOKBACK_DAYS)
                        : latestDate(priorCandles).minusDays(HISTORY_OVERLAP_DAYS);
                    List<MarketDataPipelineRecord> fetched;
                    try {
                        fetched = source.fetch(
                            dataset,
                            List.of(instrument),
                            fromDate,
                            toDate
                        );
                    } catch (NoHistoryAvailableException noHistory) {
                        store.markNoHistoryAvailable(noHistory.instrumentKey(), 0);
                        processedCursor = instrument.instrumentKey();
                        continue;
                    } catch (ProviderMappingUnavailableException mappingFailure) {
                        store.markProviderMappingUnavailable(mappingFailure.instrumentKey());
                        processedCursor = instrument.instrumentKey();
                        continue;
                    }
                    if (fetched.size() != 1
                        || !instrument.instrumentKey().equals(fetched.get(0).instrumentKey())) {
                        throw new IllegalStateException(
                            "Provider returned an incomplete history result for "
                                + instrument.instrumentKey() + "."
                        );
                    }
                    MarketDataPipelineRecord update = fetched.get(0);
                    JsonNode mergedCandles = mergeCandles(priorCandles, update.payload());
                    if (mergedCandles.size() < MINIMUM_HISTORY_BARS) {
                        store.markHistoryInsufficient(
                            instrument.instrumentKey(),
                            mergedCandles.size(),
                            MINIMUM_HISTORY_BARS
                        );
                    }
                    merged.add(new MarketDataPipelineRecord(
                        update.key(),
                        update.instrumentKey(),
                        update.ticker(),
                        update.exchange(),
                        update.mic(),
                        mergedCandles,
                        update.observedAt(),
                        update.expiresAt(),
                        update.sourceVersion()
                    ));
                    processedCursor = instrument.instrumentKey();
                }
            } catch (RuntimeException failure) {
                logHistoryBatchFailure(
                    "fetch-merge",
                    sourceName,
                    cursor,
                    processedCursor,
                    firstInstrumentKey,
                    lastInstrumentKey,
                    activeInstrumentKey,
                    instruments.size(),
                    failure
                );
                if (!merged.isEmpty()) {
                    try {
                        changed += store.upsert(dataset, sourceName, merged);
                    } catch (RuntimeException partialWriteFailure) {
                        logHistoryBatchFailure(
                            "partial-upsert",
                            sourceName,
                            cursor,
                            processedCursor,
                            firstInstrumentKey,
                            lastInstrumentKey,
                            activeInstrumentKey,
                            merged.size(),
                            partialWriteFailure
                        );
                        throw partialWriteFailure;
                    }
                    try {
                        store.saveCheckpoint(
                            sourceName,
                            dataset,
                            "RUNNING",
                            checkpoint(true, processedCursor),
                            null,
                            null
                        );
                    } catch (RuntimeException checkpointFailure) {
                        logHistoryBatchFailure(
                            "partial-checkpoint",
                            sourceName,
                            cursor,
                            processedCursor,
                            firstInstrumentKey,
                            lastInstrumentKey,
                            activeInstrumentKey,
                            merged.size(),
                            checkpointFailure
                        );
                        throw checkpointFailure;
                    }
                }
                throw failure;
            }
            try {
                changed += store.upsert(dataset, sourceName, merged);
            } catch (RuntimeException failure) {
                logHistoryBatchFailure(
                    "upsert",
                    sourceName,
                    cursor,
                    processedCursor,
                    firstInstrumentKey,
                    lastInstrumentKey,
                    null,
                    merged.size(),
                    failure
                );
                throw failure;
            }
            String previousCursor = cursor;
            cursor = instruments.get(instruments.size() - 1).instrumentKey();
            try {
                store.saveCheckpoint(
                    sourceName,
                    dataset,
                    "RUNNING",
                    checkpoint(true, cursor),
                    null,
                    null
                );
            } catch (RuntimeException failure) {
                logHistoryBatchFailure(
                    "checkpoint",
                    sourceName,
                    previousCursor,
                    cursor,
                    firstInstrumentKey,
                    lastInstrumentKey,
                    null,
                    merged.size(),
                    failure
                );
                throw failure;
            }
        }
    }

    private void logHistoryBatchFailure(
        String operation,
        String sourceName,
        String cursorBefore,
        String cursorAfter,
        String firstInstrumentKey,
        String lastInstrumentKey,
        String activeInstrumentKey,
        int instrumentCount,
        RuntimeException failure
    ) {
        if (!pipelineFailureLoggingEnabled) {
            return;
        }
        LOGGER.error(
            "pipeline_history_batch_failure jobKey=equity-history-sync "
                + "dataset=EQUITY_HISTORY source={} operation={} cursorBefore={} "
                + "cursorAfter={} instrumentCount={} firstInstrumentKey={} "
                + "lastInstrumentKey={} activeInstrumentKey={} exceptionType={} "
                + "rootCauseType={}",
            sourceName,
            operation,
            cursorBefore,
            cursorAfter,
            instrumentCount,
            firstInstrumentKey == null ? "" : firstInstrumentKey,
            lastInstrumentKey == null ? "" : lastInstrumentKey,
            activeInstrumentKey == null ? "" : activeInstrumentKey,
            failure.getClass().getName(),
            rootCause(failure).getClass().getName()
        );
    }

    private static Throwable rootCause(Throwable failure) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(
            new java.util.IdentityHashMap<>()
        );
        Throwable current = failure;
        while (current.getCause() != null && visited.add(current)) {
            current = current.getCause();
        }
        return current;
    }

    private boolean hasUnavailableHistoryMarker(MarketDataInstrument instrument) {
        try {
            JsonNode payload = objectMapper.readTree(
                instrument.sourcePayloadJson() == null ? "{}" : instrument.sourcePayloadJson()
            );
            String status = payload.path("history_status").path("status").asText();
            return "INSUFFICIENT_HISTORY".equals(status)
                || "NO_HISTORY_AVAILABLE".equals(status)
                || "PROVIDER_MAPPING_UNAVAILABLE".equals(status);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void requireCompleteBatch(
        MarketDataPipelineDataset dataset,
        List<MarketDataInstrument> instruments,
        List<MarketDataPipelineRecord> records,
        Set<String> requiredSources
    ) {
        if (records == null || records.isEmpty()) {
            throw new IllegalStateException(
                requiredSources.size() == 1
                    ? "Provider returned " + (records == null ? 0 : records.size())
                        + " of " + instruments.size() + " records for "
                        + dataset.name() + "."
                    : "Provider returned no records for " + dataset.name() + "."
            );
        }
        java.util.Set<String> expected = instruments.stream()
            .map(MarketDataInstrument::instrumentKey)
            .collect(java.util.stream.Collectors.toSet());
        Map<String, Set<String>> observedSources = new LinkedHashMap<>();
        for (MarketDataPipelineRecord record : records) {
            String recordSource = record.sourceOverride() == null
                ? source.sourceName(dataset)
                : record.sourceOverride();
            if (record.instrumentKey() == null || !expected.contains(record.instrumentKey())
                || !requiredSources.contains(recordSource)) {
                throw new IllegalStateException(
                    "Provider returned an unexpected or duplicate instrument for "
                        + dataset.name() + "."
                );
            }
            if (!observedSources
                .computeIfAbsent(record.instrumentKey(), ignored -> new java.util.HashSet<>())
                .add(recordSource)) {
                throw new IllegalStateException(
                    "Provider returned a duplicate instrument/source for "
                        + dataset.name() + "."
                );
            }
        }
        boolean incomplete = expected.stream().anyMatch(key ->
            !observedSources.getOrDefault(key, Set.of()).containsAll(requiredSources)
        );
        if (incomplete) {
            throw new IllegalStateException(
                "Provider response omitted instruments from " + dataset.name() + "."
            );
        }
    }

    private int upsertRecords(
        MarketDataPipelineDataset dataset,
        String defaultSource,
        List<MarketDataPipelineRecord> records
    ) {
        Map<String, List<MarketDataPipelineRecord>> bySource = new LinkedHashMap<>();
        for (MarketDataPipelineRecord record : records) {
            String recordSource = record.sourceOverride() == null
                ? defaultSource
                : record.sourceOverride();
            bySource.computeIfAbsent(recordSource, ignored -> new ArrayList<>()).add(record);
        }
        int changed = 0;
        for (Map.Entry<String, List<MarketDataPipelineRecord>> entry : bySource.entrySet()) {
            changed += store.upsert(dataset, entry.getKey(), entry.getValue());
        }
        return changed;
    }

    private String resumeCursor(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode saved = store.loadCheckpoint(sourceName, dataset);
        if (!isResumableCheckpoint(saved)) {
            return "";
        }
        return saved.path("cursor").asText("");
    }

    private Set<String> resumeCompletedKeys(JsonNode saved) {
        if (!saved.path("completed_keys").isArray()) {
            return new java.util.LinkedHashSet<>();
        }
        Set<String> keys = new java.util.LinkedHashSet<>();
        saved.path("completed_keys").forEach(value -> {
            if (value.isTextual() && !value.asText().isBlank()) {
                keys.add(value.asText());
            }
        });
        return keys;
    }

    private boolean isResumableCheckpoint(JsonNode saved) {
        if (saved == null || !saved.path("running").asBoolean()) {
            return false;
        }
        try {
            Instant updatedAt = Instant.parse(
                saved.path("checkpoint_updated_at").asText()
            );
            Duration age = Duration.between(updatedAt, clock.instant());
            return !age.isNegative() && age.compareTo(CHECKPOINT_RESUME_MAX_AGE) < 0;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private ObjectNode checkpoint(boolean running, String cursor) {
        ObjectNode value = objectMapper.createObjectNode();
        value.put("running", running);
        value.put("cursor", cursor == null ? "" : cursor);
        value.put("checkpoint_updated_at", clock.instant().toString());
        return value;
    }

    private ObjectNode checkpoint(
        boolean running,
        String cursor,
        Set<String> completedKeys
    ) {
        ObjectNode value = checkpoint(running, cursor);
        if (!completedKeys.isEmpty()) {
            var completed = value.putArray("completed_keys");
            completedKeys.forEach(completed::add);
        }
        return value;
    }

    private ObjectNode completedCheckpoint() {
        ObjectNode value = checkpoint(false, "");
        value.put("completed_at", clock.instant().toString());
        return value;
    }

    private boolean isFresh(
        MarketDataPipelineDataset dataset,
        Set<String> checkpointSources
    ) {
        Duration ttl = switch (dataset) {
            case INSTRUMENT_CATALOG -> Duration.ofHours(12);
            case EQUITY_QUOTES -> marketHours.isMarketOpen(clock.instant())
                ? Duration.ofSeconds(180)
                : Duration.ofSeconds(3_600);
            case EQUITY_HISTORY -> Duration.ofHours(24);
            case EQUITY_FUNDAMENTALS -> Duration.ofDays(7);
            case MACRO_CONTEXT -> Duration.ofDays(5);
            case RESEARCH_ENRICHMENT -> Duration.ofDays(7);
        };
        Instant now = clock.instant();
        for (String sourceName : checkpointSources) {
            JsonNode saved = store.loadCheckpoint(sourceName, dataset);
            if (saved == null || saved.path("running").asBoolean()) {
                return false;
            }
            try {
                Instant completedAt = Instant.parse(saved.path("completed_at").asText());
                if (completedAt.isAfter(now) || Duration.between(completedAt, now).compareTo(ttl) >= 0) {
                    return false;
                }
            } catch (RuntimeException ignored) {
                return false;
            }
        }
        return !checkpointSources.isEmpty();
    }

    private boolean isConfirmedMarketClosed(MarketDataInstrument instrument) {
        return MarketExchange.fromInstrumentExchange(instrument.exchange())
            .map(exchange -> marketHours.isConfirmedClosed(
                exchange,
                MarketSegment.EQUITY_CASH,
                clock.instant()
            ))
            .orElse(false);
    }

    private JsonNode mergeCandles(JsonNode previous, JsonNode fetched) {
        return EquityCandleHistory.mergePreservingExistingByTradeDate(
            objectMapper,
            previous,
            fetched
        );
    }

    private LocalDate latestDate(JsonNode candles) {
        LocalDate latest = null;
        for (JsonNode candle : candles) {
            LocalDate candidate = parseDate(candle.path("trade_date").asText());
            if (candidate != null && (latest == null || candidate.isAfter(latest))) {
                latest = candidate;
            }
        }
        return latest == null
            ? LocalDate.now(clock.withZone(IST)).minusDays(HISTORY_LOOKBACK_DAYS)
            : latest;
    }

    private LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private MarketDataPipelineDataset datasetForJob(String jobKey) {
        return switch (jobKey) {
            case "instrument-catalog-sync" -> MarketDataPipelineDataset.INSTRUMENT_CATALOG;
            case "equity-history-sync" -> MarketDataPipelineDataset.EQUITY_HISTORY;
            case "equity-fundamentals-sync" ->
                MarketDataPipelineDataset.EQUITY_FUNDAMENTALS;
            case "market-quotes-sync" -> MarketDataPipelineDataset.EQUITY_QUOTES;
            case "macro-context-sync" -> MarketDataPipelineDataset.MACRO_CONTEXT;
            case "research-enrichment-sync", "upstox-options-enrichment-sync",
                "yahoo-research-enrichment-sync" ->
                MarketDataPipelineDataset.RESEARCH_ENRICHMENT;
            default -> throw new IllegalArgumentException(
                "No source synchronization task is registered for " + jobKey + "."
            );
        };
    }

    private Set<String> sourcesForJob(
        String jobKey,
        MarketDataPipelineDataset dataset
    ) {
        return switch (jobKey) {
            case "upstox-options-enrichment-sync" -> Set.of("UPSTOX_OPTIONS");
            case "yahoo-research-enrichment-sync" -> Set.of("YAHOO_QUERY");
            default -> source.recordSources(dataset);
        };
    }
}
