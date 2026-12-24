package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MarketDataPipelineService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int HISTORY_LOOKBACK_DAYS = 380;
    private static final int HISTORY_OVERLAP_DAYS = 3;
    private static final int MINIMUM_HISTORY_BARS = 260;

    private final MarketDataPipelineSource source;
    private final MarketDataPipelineStore store;
    private final MarketHoursService marketHours;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int instrumentBatchSize;

    public MarketDataPipelineService(
        MarketDataPipelineSource source,
        MarketDataPipelineStore store,
        MarketHoursService marketHours,
        ObjectMapper objectMapper,
        Clock clock,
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
        this.instrumentBatchSize = instrumentBatchSize;
    }

    public int execute(String jobKey) {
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
        if (isFresh(dataset, checkpointSources)) {
            return 0;
        }
        String sourceName = source.sourceName(dataset);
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
                    yield upsertRecords(dataset, sourceName, records);
                }
                case EQUITY_HISTORY -> syncHistory(sourceName, dataset);
                case EQUITY_QUOTES, EQUITY_FUNDAMENTALS, RESEARCH_ENRICHMENT ->
                    syncInstrumentDataset(dataset, checkpointSources);
            };
            for (String checkpointSource : checkpointSources) {
                ObjectNode completed = completedCheckpoint();
                String completedAt = completed.path("completed_at").asText();
                store.saveCheckpoint(
                    checkpointSource,
                    dataset,
                    "SUCCEEDED",
                    completed,
                    completedAt,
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
            try {
                records = dataset == MarketDataPipelineDataset.RESEARCH_ENRICHMENT
                    ? source.fetchSource(dataset, sourceName, pending, null, null)
                    : source.fetch(dataset, pending, null, null);
            } catch (MarketDataPartialFetchException failure) {
                records = failure.completedRecords();
                partialFailure = failure;
            }
            validatePartialBatch(dataset, pending, records, sourceName);
            if (!records.isEmpty()) {
                changed += store.upsert(dataset, sourceName, records);
                records.stream()
                    .map(MarketDataPipelineRecord::instrumentKey)
                    .forEach(completedKeys::add);
            }
            Set<String> pendingKeys = pending.stream()
                .map(MarketDataInstrument::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            Set<String> completedInResponse = records.stream()
                .map(MarketDataPipelineRecord::instrumentKey)
                .collect(java.util.stream.Collectors.toSet());
            pendingKeys.removeAll(completedInResponse);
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
                    JsonNode priorCandles = previous.get(instrument.instrumentKey());
                    LocalDate fromDate = priorCandles == null || priorCandles.isEmpty()
                        ? toDate.minusDays(HISTORY_LOOKBACK_DAYS)
                        : latestDate(priorCandles).minusDays(HISTORY_OVERLAP_DAYS);
                    List<MarketDataPipelineRecord> fetched = source.fetch(
                        dataset,
                        List.of(instrument),
                        fromDate,
                        toDate
                    );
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
                        throw new IllegalStateException(
                            "History for " + instrument.instrumentKey() + " has only "
                                + mergedCandles.size() + " valid bars; at least "
                                + MINIMUM_HISTORY_BARS + " are required."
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
        if (saved == null || !saved.path("running").asBoolean()) {
            return "";
        }
        return saved.path("cursor").asText("");
    }

    private Set<String> resumeCompletedKeys(
        String sourceName,
        MarketDataPipelineDataset dataset
    ) {
        JsonNode saved = store.loadCheckpoint(sourceName, dataset);
        if (saved == null || !saved.path("running").asBoolean()
            || !saved.path("completed_keys").isArray()) {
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

    private ObjectNode checkpoint(boolean running, String cursor) {
        ObjectNode value = objectMapper.createObjectNode();
        value.put("running", running);
        value.put("cursor", cursor == null ? "" : cursor);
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
