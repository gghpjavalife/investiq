package com.investiq.marketdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.JobExecutionRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class LegacyInstrumentHistoryReconciler {
    public static final String LEGACY_HISTORY_SOURCE = "LEGACY_GGHP_UPSTOX";
    public static final String RECONCILED_HISTORY_SOURCE = "LEGACY_GGHP_RECONCILED";
    private static final String CANONICAL_HISTORY_SOURCE = "UPSTOX";
    private static final String RECONCILIATION_VERSION = "LEGACY_GGHP_HISTORY_V1";
    private static final int MAPPING_BATCH_SIZE = 100;
    private static final Duration LEASE_DURATION = Duration.ofHours(1);
    private static final Duration LEASE_HEARTBEAT_INTERVAL = Duration.ofMinutes(15);

    public record ReconciliationResult(
        int verifiedMappings,
        int mappingsWithHistory,
        int reconciledCandleCount,
        int updatedMappings,
        int rowsWritten
    ) { }

    public record HistoryConflict(
        String canonicalInstrumentKey,
        String ticker,
        List<String> tradeDates
    ) { }

    public record HistoryPreflight(
        int verifiedMappingCount,
        int mappingsWithLegacyHistory,
        int legacyOnlyCandleCount,
        int additionalCandleCount,
        int reconciliationOwnedRecordCount,
        int reconciliationOwnedCandleCount,
        List<HistoryConflict> conflicts,
        String inputFingerprint
    ) { }

    private final MarketDataPipelineStore store;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final JobExecutionRepository executionRepository;
    private final String universeKey;

    public LegacyInstrumentHistoryReconciler(
        MarketDataPipelineStore store,
        ObjectMapper objectMapper,
        Clock clock,
        JobExecutionRepository executionRepository,
        @Value("${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}")
        String universeKey
    ) {
        if (store == null || objectMapper == null || clock == null
            || executionRepository == null || universeKey == null || universeKey.isBlank()) {
            throw new IllegalArgumentException(
                "Legacy history reconciliation dependencies are required."
            );
        }
        this.store = store;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.executionRepository = executionRepository;
        this.universeKey = universeKey;
    }

    public ReconciliationResult reconcile() {
        try (CoordinationLease lease = acquireCoordinationLease()) {
            return reconcileUnderLease(lease);
        }
    }

    public HistoryPreflight preflight() {
        return preflight(null);
    }

    public static List<String> conflictingExecutionJobKeys() {
        List<String> jobKeys = new ArrayList<>(
            JobExecutionCoordinator.coordinatedJobKeys()
        );
        jobKeys.add(JobExecutionCoordinator.LEGACY_DATA_MIGRATION_JOB_KEY);
        return jobKeys.stream().distinct().sorted().toList();
    }

    public static List<String> coordinationLeaseKeys(String universeKey) {
        if (universeKey == null || universeKey.isBlank()) {
            throw new IllegalArgumentException("A publication universe key is required.");
        }
        List<String> leaseKeys = new ArrayList<>(conflictingExecutionJobKeys());
        leaseKeys.add(MarketDataPipelineService.SHARED_ENRICHMENT_LEASE);
        leaseKeys.add(EquitySummaryPublicationService.publicationLeaseKey(universeKey));
        return leaseKeys.stream().distinct().sorted().toList();
    }

    private ReconciliationResult reconcileUnderLease(CoordinationLease coordinationLease) {
        HistoryPreflight preflight = preflight(coordinationLease);
        if (!preflight.conflicts().isEmpty()) {
            HistoryConflict conflict = preflight.conflicts().get(0);
            throw new IllegalStateException(
                "Historical OHLCV conflicts prevent reconciliation for "
                    + conflict.ticker() + " (" + conflict.canonicalInstrumentKey()
                    + ") on " + String.join(", ", conflict.tradeDates()) + "."
            );
        }
        List<LegacyInstrumentIdentityMapping> mappings = verifiedMappings();
        int mappingsWithHistory = 0;
        int reconciledCandles = 0;
        int updatedMappings = 0;
        int rowsWritten = 0;

        for (int start = 0; start < mappings.size(); start += MAPPING_BATCH_SIZE) {
            List<LegacyInstrumentIdentityMapping> batch = mappings.subList(
                start,
                Math.min(start + MAPPING_BATCH_SIZE, mappings.size())
            );
            List<String> legacyKeys = batch.stream()
                .map(LegacyInstrumentIdentityMapping::legacyInstrumentKey)
                .toList();
            List<String> canonicalKeys = batch.stream()
                .map(LegacyInstrumentIdentityMapping::canonicalInstrumentKey)
                .toList();
            coordinationLease.assertOwned();
            Map<String, JsonNode> legacyHistories = store.loadHistories(
                LEGACY_HISTORY_SOURCE,
                legacyKeys
            );
            Map<String, JsonNode> canonicalHistories = store.loadHistories(
                CANONICAL_HISTORY_SOURCE,
                canonicalKeys
            );
            Map<String, JsonNode> reconciledHistories = store.loadHistories(
                RECONCILED_HISTORY_SOURCE,
                canonicalKeys
            );
            List<MarketDataPipelineRecord> pendingWrites = new ArrayList<>();

            for (LegacyInstrumentIdentityMapping mapping : batch) {
                JsonNode legacy = legacyHistories.get(mapping.legacyInstrumentKey());
                if (legacy == null) {
                    continue;
                }
                mappingsWithHistory++;
                JsonNode canonical = canonicalHistories.get(
                    mapping.canonicalInstrumentKey()
                );
                JsonNode previousReconciliation = reconciledHistories.get(
                    mapping.canonicalInstrumentKey()
                );
                EquityCandleHistory.requireValidDates(
                    legacy,
                    LEGACY_HISTORY_SOURCE
                );
                EquityCandleHistory.requireValidDates(
                    canonical,
                    CANONICAL_HISTORY_SOURCE
                );
                EquityCandleHistory.requireValidDates(
                    previousReconciliation,
                    RECONCILED_HISTORY_SOURCE
                );
                requireNoConflicts(mapping, legacy, canonical);
                requireNoConflicts(mapping, legacy, previousReconciliation);
                requireNoConflicts(mapping, previousReconciliation, canonical);

                JsonNode allLegacy = EquityCandleHistory.mergeByTradeDate(
                    objectMapper,
                    previousReconciliation,
                    legacy
                );
                JsonNode onlyLegacyDates = EquityCandleHistory.onlyDatesNotIn(
                    objectMapper,
                    allLegacy,
                    canonical
                );
                reconciledCandles += onlyLegacyDates.size();
                if ((previousReconciliation == null && onlyLegacyDates.isEmpty())
                    || onlyLegacyDates.equals(previousReconciliation)) {
                    continue;
                }
                pendingWrites.add(new MarketDataPipelineRecord(
                    mapping.canonicalInstrumentKey(),
                    mapping.canonicalInstrumentKey(),
                    mapping.ticker(),
                    mapping.exchange(),
                    mapping.mic(),
                    onlyLegacyDates,
                    clock.instant(),
                    null,
                    RECONCILIATION_VERSION
                ));
            }

            if (!pendingWrites.isEmpty()) {
                coordinationLease.assertOwned();
                updatedMappings += pendingWrites.size();
                rowsWritten += store.upsert(
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    RECONCILED_HISTORY_SOURCE,
                    pendingWrites
                );
            }
        }

        return new ReconciliationResult(
            mappings.size(),
            mappingsWithHistory,
            reconciledCandles,
            updatedMappings,
            rowsWritten
        );
    }

    private HistoryPreflight preflight(CoordinationLease coordinationLease) {
        List<LegacyInstrumentIdentityMapping> mappings = verifiedMappings().stream()
            .sorted(Comparator.comparing(
                LegacyInstrumentIdentityMapping::canonicalInstrumentKey
            ))
            .toList();
        int mappingsWithHistory = 0;
        int legacyOnlyCandleCount = 0;
        int additionalCandleCount = 0;
        MarketDataPipelineStore.HistorySourceSummary reconciliationOwned =
            store.summarizeHistorySource(RECONCILED_HISTORY_SOURCE);
        List<HistoryConflict> conflicts = new ArrayList<>();
        MessageDigest fingerprint = sha256Digest();

        for (int start = 0; start < mappings.size(); start += MAPPING_BATCH_SIZE) {
            List<LegacyInstrumentIdentityMapping> batch = mappings.subList(
                start,
                Math.min(start + MAPPING_BATCH_SIZE, mappings.size())
            );
            List<String> legacyKeys = batch.stream()
                .map(LegacyInstrumentIdentityMapping::legacyInstrumentKey)
                .toList();
            List<String> canonicalKeys = batch.stream()
                .map(LegacyInstrumentIdentityMapping::canonicalInstrumentKey)
                .toList();
            if (coordinationLease != null) {
                coordinationLease.assertOwned();
            }
            Map<String, JsonNode> legacyHistories = store.loadHistories(
                LEGACY_HISTORY_SOURCE,
                legacyKeys
            );
            Map<String, JsonNode> canonicalHistories = store.loadHistories(
                CANONICAL_HISTORY_SOURCE,
                canonicalKeys
            );
            Map<String, JsonNode> reconciledHistories = store.loadHistories(
                RECONCILED_HISTORY_SOURCE,
                canonicalKeys
            );

            for (LegacyInstrumentIdentityMapping mapping : batch) {
                JsonNode legacy = legacyHistories.get(mapping.legacyInstrumentKey());
                JsonNode canonical = canonicalHistories.get(
                    mapping.canonicalInstrumentKey()
                );
                JsonNode previousReconciliation = reconciledHistories.get(
                    mapping.canonicalInstrumentKey()
                );
                updateFingerprint(fingerprint, mapping.legacyInstrumentKey());
                updateFingerprint(fingerprint, mapping.canonicalInstrumentKey());
                updateFingerprint(fingerprint, mapping.ticker());
                updateFingerprint(fingerprint, mapping.exchange());
                updateFingerprint(fingerprint, mapping.mic());
                updateFingerprint(fingerprint, legacy);
                updateFingerprint(fingerprint, canonical);
                updateFingerprint(fingerprint, previousReconciliation);

                EquityCandleHistory.requireValidDates(legacy, LEGACY_HISTORY_SOURCE);
                EquityCandleHistory.requireValidDates(canonical, CANONICAL_HISTORY_SOURCE);
                EquityCandleHistory.requireValidDates(
                    previousReconciliation,
                    RECONCILED_HISTORY_SOURCE
                );
                Set<LocalDate> conflictingDates = new TreeSet<>();
                conflictingDates.addAll(
                    EquityCandleHistory.conflictingDates(legacy, canonical)
                );
                conflictingDates.addAll(
                    EquityCandleHistory.conflictingDates(legacy, previousReconciliation)
                );
                conflictingDates.addAll(
                    EquityCandleHistory.conflictingDates(
                        previousReconciliation,
                        canonical
                    )
                );
                if (!conflictingDates.isEmpty()) {
                    conflicts.add(new HistoryConflict(
                        mapping.canonicalInstrumentKey(),
                        mapping.ticker(),
                        conflictingDates.stream().map(LocalDate::toString).toList()
                    ));
                }
                if (legacy == null) {
                    continue;
                }
                mappingsWithHistory++;
                JsonNode allLegacy = EquityCandleHistory.mergeByTradeDate(
                    objectMapper,
                    previousReconciliation,
                    legacy
                );
                JsonNode onlyLegacyDates = EquityCandleHistory.onlyDatesNotIn(
                    objectMapper,
                    allLegacy,
                    canonical
                );
                legacyOnlyCandleCount += onlyLegacyDates.size();
                additionalCandleCount += EquityCandleHistory.onlyDatesNotIn(
                    objectMapper,
                    onlyLegacyDates,
                    previousReconciliation
                ).size();
            }
        }

        return new HistoryPreflight(
            mappings.size(),
            mappingsWithHistory,
            legacyOnlyCandleCount,
            additionalCandleCount,
            reconciliationOwned.recordCount(),
            reconciliationOwned.candleCount(),
            List.copyOf(conflicts),
            HexFormat.of().formatHex(fingerprint.digest())
        );
    }

    public ReconciliationResult reverse() {
        try (CoordinationLease lease = acquireCoordinationLease()) {
            return reverseUnderLease(lease);
        }
    }

    private ReconciliationResult reverseUnderLease(CoordinationLease coordinationLease) {
        List<LegacyInstrumentIdentityMapping> mappings = verifiedMappings();
        int updatedMappings = 0;
        int rowsWritten = 0;
        for (int start = 0; start < mappings.size(); start += MAPPING_BATCH_SIZE) {
            List<LegacyInstrumentIdentityMapping> batch = mappings.subList(
                start,
                Math.min(start + MAPPING_BATCH_SIZE, mappings.size())
            );
            List<String> canonicalKeys = batch.stream()
                .map(LegacyInstrumentIdentityMapping::canonicalInstrumentKey)
                .toList();
            coordinationLease.assertOwned();
            Map<String, JsonNode> reconciledHistories = store.loadHistories(
                RECONCILED_HISTORY_SOURCE,
                canonicalKeys
            );
            List<MarketDataPipelineRecord> pendingWrites = new ArrayList<>();
            for (LegacyInstrumentIdentityMapping mapping : batch) {
                JsonNode existing = reconciledHistories.get(
                    mapping.canonicalInstrumentKey()
                );
                if (existing == null || existing.isEmpty()) {
                    continue;
                }
                pendingWrites.add(new MarketDataPipelineRecord(
                    mapping.canonicalInstrumentKey(),
                    mapping.canonicalInstrumentKey(),
                    mapping.ticker(),
                    mapping.exchange(),
                    mapping.mic(),
                    objectMapper.createArrayNode(),
                    clock.instant(),
                    null,
                    RECONCILIATION_VERSION
                ));
            }
            if (!pendingWrites.isEmpty()) {
                coordinationLease.assertOwned();
                updatedMappings += pendingWrites.size();
                rowsWritten += store.upsert(
                    MarketDataPipelineDataset.EQUITY_HISTORY,
                    RECONCILED_HISTORY_SOURCE,
                    pendingWrites
                );
            }
        }
        return new ReconciliationResult(
            mappings.size(),
            updatedMappings,
            0,
            updatedMappings,
            rowsWritten
        );
    }

    private CoordinationLease acquireCoordinationLease() {
        if (!executionRepository.supportsCrossProcessLeases()) {
            throw new IllegalStateException(
                "Legacy history reconciliation requires durable cross-process job leases."
            );
        }
        List<String> conflictingJobKeys = conflictingExecutionJobKeys();
        for (String jobKey : conflictingJobKeys) {
            List<JobExecution> running = executionRepository.findRunningExecutions(jobKey);
            if (!running.isEmpty()) {
                JobExecution execution = running.get(0);
                throw new IllegalStateException(
                    "Legacy history reconciliation is blocked by running job "
                        + jobKey + " (" + execution.executionId() + ")."
                );
            }
        }

        String owner = UUID.randomUUID().toString();
        List<DurableJobLease> acquiredLeases = new ArrayList<>();
        try {
            for (String leaseKey : coordinationLeaseKeys(universeKey)) {
                DurableJobLease lease = DurableJobLease.tryAcquire(
                    executionRepository,
                    clock,
                    leaseKey,
                    owner,
                    LEASE_DURATION,
                    LEASE_HEARTBEAT_INTERVAL,
                    Thread.currentThread()
                ).orElseThrow(() -> new IllegalStateException(
                    "Legacy history reconciliation is blocked by lease " + leaseKey + "."
                ));
                acquiredLeases.add(lease);
            }
            return new CoordinationLease(acquiredLeases);
        } catch (RuntimeException failure) {
            closeLeases(acquiredLeases, failure);
            throw failure;
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }

    private static void updateFingerprint(MessageDigest digest, String value) {
        updateFingerprint(digest, value == null ? null : value.getBytes(StandardCharsets.UTF_8));
    }

    private static void updateFingerprint(MessageDigest digest, JsonNode value) {
        updateFingerprint(
            digest,
            value == null ? null : value.toString().getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void updateFingerprint(MessageDigest digest, byte[] value) {
        if (value == null) {
            digest.update((byte) 0);
            return;
        }
        digest.update((byte) 1);
        digest.update(value);
        digest.update((byte) 0);
    }

    private static void closeLeases(
        List<DurableJobLease> leases,
        RuntimeException failure
    ) {
        for (int index = leases.size() - 1; index >= 0; index--) {
            try {
                leases.get(index).close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
        }
    }

    private static final class CoordinationLease implements AutoCloseable {
        private final List<DurableJobLease> leases;

        private CoordinationLease(List<DurableJobLease> leases) {
            this.leases = List.copyOf(leases);
        }

        private void assertOwned() {
            for (DurableJobLease lease : leases) {
                lease.assertOwned();
            }
        }

        @Override
        public void close() {
            RuntimeException failure = null;
            for (int index = leases.size() - 1; index >= 0; index--) {
                try {
                    leases.get(index).close();
                } catch (RuntimeException closeFailure) {
                    if (failure == null) {
                        failure = closeFailure;
                    } else {
                        failure.addSuppressed(closeFailure);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private List<LegacyInstrumentIdentityMapping> verifiedMappings() {
        List<LegacyInstrumentIdentityMapping> mappings =
            store.loadVerifiedLegacyInstrumentMappings();
        java.util.Set<String> legacyKeys = new java.util.HashSet<>();
        java.util.Set<String> canonicalKeys = new java.util.HashSet<>();
        for (LegacyInstrumentIdentityMapping mapping : mappings) {
            if (!legacyKeys.add(mapping.legacyInstrumentKey())
                || !canonicalKeys.add(mapping.canonicalInstrumentKey())) {
                throw new IllegalStateException(
                    "Legacy instrument identity mappings are not one-to-one."
                );
            }
        }
        return mappings;
    }

    private void requireNoConflicts(
        LegacyInstrumentIdentityMapping mapping,
        JsonNode first,
        JsonNode second
    ) {
        if (!EquityCandleHistory.conflictingDates(first, second).isEmpty()) {
            throw new IllegalStateException(
                "Historical OHLCV conflicts prevent reconciliation for "
                    + mapping.ticker() + " (" + mapping.canonicalInstrumentKey() + ")."
            );
        }
    }
}
