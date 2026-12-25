package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MarketDataPipelineService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int HISTORY_LOOKBACK_DAYS = 380;
    private static final int HISTORY_OVERLAP_DAYS = 3;
    private static final int MINIMUM_HISTORY_BARS = 260;
    private static final String PRIORITY_CHECKPOINT_SOURCE = "INVESTIQ_PRIORITY_STAGE3";
    private static final String SHARED_ENRICHMENT_LEASE = "investiq-stage3-enrichment";
    private static final int PRIORITY_ENRICHMENT_WRITE_BATCH_SIZE = 25;
    private static final Duration CHECKPOINT_RESUME_MAX_AGE = Duration.ofHours(24);

    public record PriorityStage3RefreshResult(
        int selected,
        int due,
        int refreshed,
        int failures,
        boolean publicationPending
    ) { }

    private final MarketDataPipelineSource source;
    private final MarketDataPipelineStore store;
    private final MarketHoursService marketHours;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JobExecutionRepository executionRepository;
    private final int instrumentBatchSize;

    @Autowired
    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        @Value("${investiq.market-data.instrument-batch-size:500}") int instrumentBatchSize
    ) {
        if (instrumentBatchSize < 1 || instrumentBatchSize > 500) {
            throw new IllegalArgumentException(
                "Instrument batch size must be between 1 and 500."
            );
        }
        this.source = source;
        this.store = store;
        this.marketHours = marketHours;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.executionRepository = executionRepository;
        this.instrumentBatchSize = instrumentBatchSize;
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
            instrumentBatchSize
        );
    }

    public int execute(String jobKey) {
        return execute(jobKey, false);
    }

    public int executeScheduled(String jobKey) {
        return execute(jobKey, "market-quotes-sync".equals(jobKey));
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
        String cursor = resumeCursor(sourceName, dataset);
        Set<String> completedKeys = resumeCompletedKeys(sourceName, dataset);
        int changed = 0;
        boolean foundAny = false;
        store.saveCheckpoint(
            sourceName,
            dataset,
            "RUNNING",
            checkpoint(true, cursor, completedKeys),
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
            if (pending.isEmpty()) {
                cursor = instruments.get(instruments.size() - 1).instrumentKey();
                completedKeys.clear();
                store.saveCheckpoint(
                    sourceName,
                    dataset,
                    "RUNNING",
                    checkpoint(true, cursor),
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
                    checkpoint(true, cursor, completedKeys),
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
            cursor = instruments.get(instruments.size() - 1).instrumentKey();
            completedKeys.clear();
            store.saveCheckpoint(
                sourceName,
                dataset,
                "RUNNING",
                checkpoint(true, cursor),
                null,
                null
            );
        }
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

    private int syncHistory(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        String cursor = resumeCursor(sourceName, dataset);
        LocalDate toDate = marketHours.latestCompletedTradingDate(clock.instant());
        int changed = 0;
        boolean foundAny = false;
        int historyPageSize = Math.min(instrumentBatchSize, 25);
        store.saveCheckpoint(
            sourceName, dataset, "RUNNING", checkpoint(true, cursor), null, null
        );
        while (true) {
            List<MarketDataInstrument> instruments = store.loadInstrumentsAfter(
                cursor,
                historyPageSize
            );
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
            Map<String, JsonNode> previous = store.loadHistories(sourceName, keys);
            List<MarketDataPipelineRecord> merged = new ArrayList<>();
            String processedCursor = cursor;
            try {
                for (MarketDataInstrument instrument : instruments) {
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
                if (!merged.isEmpty()) {
                    changed += store.upsert(dataset, sourceName, merged);
                    store.saveCheckpoint(
                        sourceName,
                        dataset,
                        "RUNNING",
                        checkpoint(true, processedCursor),
                        null,
                        null
                    );
                }
                throw failure;
            }
            changed += store.upsert(dataset, sourceName, merged);
            cursor = instruments.get(instruments.size() - 1).instrumentKey();
            store.saveCheckpoint(
                sourceName,
                dataset,
                "RUNNING",
                checkpoint(true, cursor),
                null,
                null
            );
        }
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

    private Set<String> resumeCompletedKeys(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode saved = store.loadCheckpoint(sourceName, dataset);
        if (!isResumableCheckpoint(saved) || !saved.path("completed_keys").isArray()) {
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

    private JsonNode mergeCandles(JsonNode previous, JsonNode fetched) {
        TreeMap<LocalDate, JsonNode> byDate = new TreeMap<>();
        addCandles(byDate, previous);
        addCandles(byDate, fetched);
        var merged = objectMapper.createArrayNode();
        byDate.values().forEach(candle -> merged.add(candle.deepCopy()));
        return merged;
    }

    private void addCandles(TreeMap<LocalDate, JsonNode> byDate, JsonNode candles) {
        if (candles == null || !candles.isArray()) {
            return;
        }
        for (JsonNode candle : candles) {
            LocalDate date = parseDate(candle.path("trade_date").asText());
            if (date != null) {
                byDate.put(date, candle);
            }
        }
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
