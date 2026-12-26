package com.investiq.scheduling.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler;
import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler.HistoryPreflight;
import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler.ReconciliationResult;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.LegacyHistoryReconciliationConfirmationRequest;
import com.investiq.scheduling.model.LegacyHistoryReconciliationExecutionResponse;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightResponse;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightResponse.ActivePublication;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightResponse.ExecutionConflict;
import com.investiq.scheduling.model.LegacyHistoryReconciliationPreflightResponse.HistoryConflict;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@Profile("local")
@ConditionalOnExpression(
    "!${investiq.scheduling.enabled:false} "
        + "&& ${investiq.scheduling.manual.enabled:false}"
)
public class ManualLegacyHistoryReconciliationService {
    private static final Duration CONFIRMATION_TTL = Duration.ofMinutes(10);
    private static final Duration RUN_LEASE_DURATION = Duration.ofHours(1);
    private static final Duration RUN_LEASE_HEARTBEAT = Duration.ofMinutes(15);

    private record Snapshot(
        HistoryPreflight history,
        List<ExecutionConflict> executions,
        List<String> leases,
        ActivePublication publication
    ) { }

    private record PendingConfirmation(String code, Instant expiresAt, Snapshot snapshot) { }

    private final JobExecutionCoordinator coordinator;
    private final LegacyInstrumentHistoryReconciler reconciler;
    private final JobExecutionRepository executionRepository;
    private final EquityPublicationStore publicationStore;
    private final ManualPipelineExecutionService manualPipelineExecutionService;
    private final Clock clock;
    private final String universeKey;
    private final Map<UUID, PendingConfirmation> confirmations = new ConcurrentHashMap<>();

    @Autowired
    public ManualLegacyHistoryReconciliationService(
        JobExecutionCoordinator coordinator,
        LegacyInstrumentHistoryReconciler reconciler,
        JobExecutionRepository executionRepository,
        EquityPublicationStore publicationStore,
        ManualPipelineExecutionService manualPipelineExecutionService,
        Clock clock,
        Environment environment,
        @Value("${investiq.scheduling.enabled:false}") boolean schedulerEnabled,
        @Value("${investiq.scheduling.manual.enabled:false}") boolean manualEnabled,
        @Value("${investiq.scheduling.execution-store:memory}") String executionStore,
        @Value("${investiq.market-data.publication.universe-key:NSE_BSE_EQUITIES}")
        String universeKey
    ) {
        this(
            coordinator,
            reconciler,
            executionRepository,
            publicationStore,
            manualPipelineExecutionService,
            clock,
            schedulerEnabled,
            manualEnabled,
            executionStore,
            universeKey,
            environment.acceptsProfiles(Profiles.of("local"))
        );
    }

    ManualLegacyHistoryReconciliationService(
        JobExecutionCoordinator coordinator,
        LegacyInstrumentHistoryReconciler reconciler,
        JobExecutionRepository executionRepository,
        EquityPublicationStore publicationStore,
        ManualPipelineExecutionService manualPipelineExecutionService,
        Clock clock,
        boolean schedulerEnabled,
        boolean manualEnabled,
        String executionStore,
        String universeKey,
        boolean localProfile
    ) {
        if (!localProfile || schedulerEnabled || !manualEnabled
            || !"turso".equalsIgnoreCase(executionStore)
            || executionRepository == null
            || !executionRepository.supportsCrossProcessLeases()
            || coordinator == null || reconciler == null || publicationStore == null
            || manualPipelineExecutionService == null
            || clock == null || universeKey == null || universeKey.isBlank()) {
            throw new IllegalStateException(
                "Manual reconciliation requires local mode, explicit manual execution, "
                    + "disabled scheduling, shared operator authentication, "
                    + "and durable Turso leases."
            );
        }
        this.coordinator = coordinator;
        this.reconciler = reconciler;
        this.executionRepository = executionRepository;
        this.publicationStore = publicationStore;
        this.manualPipelineExecutionService = manualPipelineExecutionService;
        this.clock = clock;
        this.universeKey = universeKey;
    }

    public LegacyHistoryReconciliationPreflightResponse preflight(
        String runIdValue,
        String suppliedToken
    ) {
        authorize(suppliedToken);
        UUID runId = parseRunId(runIdValue);
        String idempotencyKey = idempotencyKey(runId);
        if (executionRepository.findByIdempotencyKey(
            JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY,
            idempotencyKey
        ).isPresent()) {
            throw conflict("That reconciliation run ID has already been used.");
        }
        confirmations.entrySet().removeIf(entry ->
            !clock.instant().isBefore(entry.getValue().expiresAt())
        );

        Snapshot snapshot = captureSnapshot(runId, true);
        List<String> blockingReasons = blockingReasons(snapshot);
        String confirmationCode = null;
        Instant expiresAt = null;
        if (blockingReasons.isEmpty()) {
            confirmationCode = UUID.randomUUID().toString();
            expiresAt = clock.instant().plus(CONFIRMATION_TTL);
            PendingConfirmation pending = new PendingConfirmation(
                confirmationCode,
                expiresAt,
                snapshot
            );
            if (confirmations.putIfAbsent(runId, pending) != null) {
                throw conflict("A preflight confirmation already exists for that run ID.");
            }
        }
        return response(runId, snapshot, blockingReasons, confirmationCode, expiresAt);
    }

    public LegacyHistoryReconciliationExecutionResponse confirm(
        LegacyHistoryReconciliationConfirmationRequest request,
        String suppliedToken
    ) {
        authorize(suppliedToken);
        if (request == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "A run ID and preflight confirmation code are required."
            );
        }
        UUID runId = parseRunId(request.runId());
        PendingConfirmation pending = confirmations.get(runId);
        if (pending == null) {
            throw conflict("No valid preflight confirmation exists for that run ID.");
        }
        if (!clock.instant().isBefore(pending.expiresAt())) {
            confirmations.remove(runId, pending);
            throw conflict("The preflight confirmation has expired.");
        }
        if (request.confirmationCode() == null
            || !MessageDigest.isEqual(
                pending.code().getBytes(StandardCharsets.UTF_8),
                request.confirmationCode().getBytes(StandardCharsets.UTF_8)
            )) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "The preflight confirmation code is invalid."
            );
        }

        String idempotencyKey = idempotencyKey(runId);
        if (executionRepository.findByIdempotencyKey(
            JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY,
            idempotencyKey
        ).isPresent()) {
            confirmations.remove(runId, pending);
            throw conflict("That reconciliation run ID has already been used.");
        }

        String owner = UUID.randomUUID().toString();
        DurableJobLease runLease = DurableJobLease.tryAcquire(
            executionRepository,
            clock,
            runLeaseKey(runId),
            owner,
            RUN_LEASE_DURATION,
            RUN_LEASE_HEARTBEAT,
            Thread.currentThread()
        ).orElseThrow(() ->
            conflict("Another confirmation is already processing that run ID.")
        );
        try (runLease) {
            runLease.assertOwned();
            return confirmUnderRunLease(runId, idempotencyKey, pending);
        }
    }

    private LegacyHistoryReconciliationExecutionResponse confirmUnderRunLease(
        UUID runId,
        String idempotencyKey,
        PendingConfirmation pending
    ) {
        Snapshot current = captureSnapshot(runId, false);
        List<String> blockingReasons = blockingReasons(current);
        if (!blockingReasons.isEmpty() || !pending.snapshot().equals(current)) {
            confirmations.remove(runId, pending);
            throw conflict(
                "Preflight state changed or a conflict appeared; request a new preflight."
            );
        }
        if (!confirmations.remove(runId, pending)) {
            throw conflict("The preflight confirmation was already consumed.");
        }

        AtomicReference<ReconciliationResult> result = new AtomicReference<>();
        JobExecution execution;
        try {
            execution = coordinator.executeManuallyOnce(
                JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY,
                idempotencyKey,
                () -> result.set(reconciler.reconcile())
            );
        } catch (JobExecutionCoordinator.DuplicateExecutionException duplicate) {
            throw conflict("That reconciliation run ID has already been used.");
        }
        if (execution.state() != JobExecutionState.SUCCEEDED || result.get() == null) {
            throw conflict(
                "Reconciliation execution " + execution.executionId() + " ended in "
                    + execution.state() + " with error code "
                    + execution.errorCode() + "."
            );
        }
        return new LegacyHistoryReconciliationExecutionResponse(
            runId.toString(),
            execution.executionId(),
            execution.state().name(),
            result.get()
        );
    }

    private Snapshot captureSnapshot(UUID runId, boolean includeRunLease) {
        HistoryPreflight history = reconciler.preflight();
        List<String> executionKeys = new ArrayList<>(
            LegacyInstrumentHistoryReconciler.conflictingExecutionJobKeys()
        );
        executionKeys.add(
            JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY
        );
        List<ExecutionConflict> activeExecutions = new ArrayList<>();
        for (String jobKey : executionKeys.stream().distinct().sorted().toList()) {
            executionRepository.findRunningExecutions(jobKey).stream()
                .sorted(Comparator.comparing(JobExecution::executionId))
                .forEach(execution -> activeExecutions.add(
                    new ExecutionConflict(jobKey, execution.executionId())
                ));
        }

        List<String> leaseKeys = new ArrayList<>(
            LegacyInstrumentHistoryReconciler.coordinationLeaseKeys(universeKey)
        );
        leaseKeys.add(
            JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY
        );
        if (includeRunLease) {
            leaseKeys.add(runLeaseKey(runId));
        }
        List<String> activeLeases = executionRepository.findActiveLeaseKeys(
            leaseKeys.stream().distinct().sorted().toList(),
            clock.instant()
        );
        JsonNode active = publicationStore.loadActivePublication(universeKey);
        ActivePublication publication = active == null ? null : new ActivePublication(
            text(active, "universe_key"),
            text(active, "publication_id"),
            text(active, "status"),
            text(active, "published_at"),
            active.path("total_symbols").asInt(),
            text(active, "content_hash")
        );
        return new Snapshot(
            history,
            List.copyOf(activeExecutions),
            List.copyOf(activeLeases),
            publication
        );
    }

    private List<String> blockingReasons(Snapshot snapshot) {
        List<String> reasons = new ArrayList<>();
        if (snapshot.history().verifiedMappingCount() == 0) {
            reasons.add("No verified canonical mappings are available.");
        }
        if (!snapshot.history().conflicts().isEmpty()) {
            reasons.add("Historical OHLCV conflicts require resolution.");
        }
        if (!snapshot.executions().isEmpty()) {
            reasons.add("A conflicting execution is RUNNING.");
        }
        if (!snapshot.leases().isEmpty()) {
            reasons.add("A conflicting durable lease is active.");
        }
        if (snapshot.publication() == null
            || !"READY".equals(snapshot.publication().status())
            || snapshot.publication().publicationId() == null
            || snapshot.publication().publicationId().isBlank()) {
            reasons.add("There is no active READY publication.");
        }
        return List.copyOf(reasons);
    }

    private LegacyHistoryReconciliationPreflightResponse response(
        UUID runId,
        Snapshot snapshot,
        List<String> blockingReasons,
        String confirmationCode,
        Instant expiresAt
    ) {
        List<HistoryConflict> historyConflicts = snapshot.history().conflicts().stream()
            .map(conflict -> new HistoryConflict(
                conflict.canonicalInstrumentKey(),
                conflict.ticker(),
                conflict.tradeDates()
            ))
            .toList();
        return new LegacyHistoryReconciliationPreflightResponse(
            runId.toString(),
            blockingReasons.isEmpty(),
            confirmationCode,
            expiresAt,
            snapshot.history().verifiedMappingCount(),
            snapshot.history().mappingsWithLegacyHistory(),
            snapshot.history().legacyOnlyCandleCount(),
            snapshot.history().additionalCandleCount(),
            snapshot.history().reconciliationOwnedRecordCount(),
            snapshot.history().reconciliationOwnedCandleCount(),
            historyConflicts,
            snapshot.executions(),
            snapshot.leases(),
            snapshot.publication(),
            snapshot.history().inputFingerprint(),
            blockingReasons
        );
    }

    private void authorize(String suppliedToken) {
        manualPipelineExecutionService.authorizeOperator(suppliedToken);
    }

    private UUID parseRunId(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "The reconciliation run identifier must be a UUID."
            );
        }
    }

    private String idempotencyKey(UUID runId) {
        return "manual-" + runId + "-"
            + JobExecutionCoordinator.LEGACY_HISTORY_RECONCILIATION_JOB_KEY;
    }

    private String runLeaseKey(UUID runId) {
        return "manual-history-reconciliation-run:" + runId;
    }

    private String text(JsonNode row, String field) {
        JsonNode value = row.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
