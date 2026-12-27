package com.investiq.scheduling.service;

import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.ManualHistoryBackfillDryRunResponse;
import com.investiq.scheduling.model.ManualHistoryBackfillExecutionResponse;
import com.investiq.scheduling.model.ManualHistoryBackfillRequest;
import com.investiq.scheduling.model.ManualPipelineExecutionRequest;
import com.investiq.scheduling.model.ManualPipelineExecutionResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@Profile("local")
@ConditionalOnProperty(
    name = "investiq.scheduling.manual.enabled",
    havingValue = "true"
)
public class ManualPipelineExecutionService {
    public static final String OPERATOR_HEADER = "X-InvestIQ-Operator-Token";
    private static final List<String> PIPELINE_ORDER = List.of(
        "instrument-catalog-sync",
        "equity-fundamentals-sync",
        "equity-history-sync",
        "market-quotes-sync",
        "equity-summary-publication"
    );

    private final JobExecutionCoordinator coordinator;
    private final MarketDataPipelineService pipeline;
    private final EquitySummaryPublicationService publication;
    private final String operatorToken;

    @Autowired
    public ManualPipelineExecutionService(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        JobExecutionRepository executionRepository,
        Environment environment,
        @Value("${investiq.scheduling.manual.operator-token:}") String operatorToken,
        @Value("${investiq.scheduling.enabled:false}") boolean schedulerEnabled,
        @Value("${investiq.scheduling.execution-store:memory}") String executionStore
    ) {
        this(
            coordinator,
            pipeline,
            publication,
            executionRepository,
            operatorToken,
            schedulerEnabled,
            executionStore,
            environment.acceptsProfiles(Profiles.of("local"))
        );
    }

    ManualPipelineExecutionService(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        JobExecutionRepository executionRepository,
        String operatorToken,
        boolean schedulerEnabled,
        String executionStore,
        boolean localProfile
    ) {
        if (!localProfile || schedulerEnabled || operatorToken == null
            || operatorToken.length() < 32
            || !"turso".equalsIgnoreCase(executionStore)
            || executionRepository == null
            || !executionRepository.supportsCrossProcessLeases()) {
            throw new IllegalStateException(
                "Manual execution requires local mode, a long operator token, "
                    + "disabled scheduling, and durable Turso leases."
            );
        }
        this.coordinator = coordinator;
        this.pipeline = pipeline;
        this.publication = publication;
        this.operatorToken = operatorToken;
    }

    public ManualPipelineExecutionResponse execute(
        ManualPipelineExecutionRequest request,
        String suppliedToken
    ) {
        authorizeOperator(suppliedToken);
        UUID runId = validateRequest(request);
        List<String> targetedInstrumentKeys = validateTargetedInstrumentKeys(request);
        List<ManualPipelineExecutionResponse.JobResult> results = new ArrayList<>();
        for (String jobKey : request.jobKeys()) {
            JobExecution execution = coordinator.executeManually(
                jobKey,
                idempotencyKey(runId, jobKey, targetedInstrumentKeys),
                () -> runJob(jobKey, targetedInstrumentKeys)
            );
            if (execution.state() != JobExecutionState.SUCCEEDED) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Manual pipeline execution stopped at " + jobKey
                        + " with state " + execution.state() + "."
                );
            }
            results.add(new ManualPipelineExecutionResponse.JobResult(
                jobKey,
                execution.executionId(),
                execution.state().name(),
                execution.attempt(),
                execution.errorCode()
            ));
        }
        return new ManualPipelineExecutionResponse(
            runId.toString(),
            false,
            List.copyOf(results)
        );
    }

    public ManualHistoryBackfillDryRunResponse dryRunHistoryBackfill(
        ManualHistoryBackfillRequest request,
        String suppliedToken
    ) {
        authorizeOperator(suppliedToken);
        UUID runId = validateBackfillRequest(request);
        MarketDataPipelineService.HistoryBackfillDryRun dryRun =
            pipeline.dryRunHistoryBackfill(
                request.fromDate(),
                request.toDate(),
                request.instrumentKeys()
            );
        return new ManualHistoryBackfillDryRunResponse(
            runId.toString(),
            dryRun.fromDate(),
            dryRun.toDate(),
            dryRun.selectedInstrumentCount(),
            dryRun.estimatedProviderRequests(),
            dryRun.remainingProviderRequests(),
            dryRun.persistenceBatchSize(),
            dryRun.expectedPersistenceBatches(),
            dryRun.maxRequestsPerInvocation(),
            dryRun.expectedInvocations(),
            dryRun.checkpointIdentity(),
            dryRun.checkpointStatus(),
            dryRun.resumeAfterInstrumentKey()
        );
    }

    public ManualHistoryBackfillExecutionResponse executeHistoryBackfill(
        ManualHistoryBackfillRequest request,
        String suppliedToken
    ) {
        authorizeOperator(suppliedToken);
        UUID runId = validateBackfillRequest(request);
        if (!request.confirmed()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Explicit confirmation is required to execute a history backfill."
            );
        }

        pipeline.dryRunHistoryBackfill(
            request.fromDate(),
            request.toDate(),
            request.instrumentKeys()
        );
        AtomicReference<MarketDataPipelineService.HistoryBackfillExecution> result =
            new AtomicReference<>();
        JobExecution execution;
        try {
            execution = coordinator.executeManuallyOnce(
                "equity-history-sync",
                "manual-history-backfill-" + runId,
                () -> result.set(pipeline.executeHistoryBackfill(
                    request.fromDate(),
                    request.toDate(),
                    request.instrumentKeys()
                ))
            );
        } catch (JobExecutionCoordinator.DuplicateExecutionException duplicate) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "This history backfill runId was already used; use a new UUID to resume."
            );
        }
        MarketDataPipelineService.HistoryBackfillExecution backfill = result.get();
        if (execution.state() != JobExecutionState.SUCCEEDED || backfill == null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Manual history backfill ended with state " + execution.state() + "."
            );
        }
        return new ManualHistoryBackfillExecutionResponse(
            runId.toString(),
            backfill.checkpointIdentity(),
            execution.executionId(),
            execution.state().name(),
            backfill.complete(),
            backfill.selectedInstrumentCount(),
            backfill.providerRequestsThisInvocation(),
            backfill.emptyResponsesThisInvocation(),
            backfill.candlesAddedThisInvocation(),
            backfill.rowsWrittenThisInvocation(),
            backfill.remainingProviderRequests(),
            backfill.resumeAfterInstrumentKey()
        );
    }

    public void authorizeOperator(String suppliedToken) {
        if (suppliedToken == null || suppliedToken.isBlank()
            || !MessageDigest.isEqual(
                operatorToken.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8)
            )) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Manual pipeline operator authorization is required."
            );
        }
    }

    private UUID validateRequest(ManualPipelineExecutionRequest request) {
        if (request == null || request.runId() == null || request.jobKeys() == null
            || request.jobKeys().isEmpty()
            || request.jobKeys().size() > PIPELINE_ORDER.size()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "A run identifier and an ordered pipeline stage prefix are required."
            );
        }
        UUID runId;
        try {
            runId = UUID.fromString(request.runId());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "The manual pipeline run identifier must be a UUID."
            );
        }
        boolean standaloneQuoteRefresh =
            request.jobKeys().equals(List.of("market-quotes-sync"));
        boolean standaloneHistorySync =
            request.jobKeys().equals(List.of("equity-history-sync"));
        boolean standaloneHistoryAttestation =
            request.jobKeys().equals(List.of("equity-history-attestation"));
        boolean standalonePublication =
            request.jobKeys().equals(List.of("equity-summary-publication"));
        if (!standaloneQuoteRefresh && !standaloneHistorySync
            && !standaloneHistoryAttestation && !standalonePublication
            && !PIPELINE_ORDER.subList(0, request.jobKeys().size()).equals(request.jobKeys())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Manual pipeline stages must be an ordered prefix of the supported pipeline."
            );
        }
        return runId;
    }

    private List<String> validateTargetedInstrumentKeys(
        ManualPipelineExecutionRequest request
    ) {
        List<String> instrumentKeys = request.instrumentKeys();
        if (instrumentKeys == null) {
            return null;
        }
        if (!request.jobKeys().equals(List.of("market-quotes-sync"))
            || instrumentKeys.isEmpty()
            || instrumentKeys.size() > MarketDataPipelineService.MAX_TARGETED_QUOTE_INSTRUMENTS) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Explicit instrument keys are supported only for a non-empty targeted "
                    + "market-quotes-sync selection of at most "
                    + MarketDataPipelineService.MAX_TARGETED_QUOTE_INSTRUMENTS + " keys."
            );
        }
        HashSet<String> uniqueKeys = new HashSet<>();
        for (String instrumentKey : instrumentKeys) {
            if (!MarketDataPipelineService.isCanonicalInstrumentKey(instrumentKey)
                || !uniqueKeys.add(instrumentKey)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Targeted quote instrument keys must be valid and unique canonical keys."
                );
            }
        }
        return uniqueKeys.stream().sorted().toList();
    }

    private UUID validateBackfillRequest(ManualHistoryBackfillRequest request) {
        if (request == null || request.runId() == null
            || request.fromDate() == null || request.toDate() == null
            || request.instrumentKeys() == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "A runId, explicit date range, and canonical instrument keys are required."
            );
        }
        try {
            return UUID.fromString(request.runId());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "The history backfill runId must be a UUID."
            );
        }
    }

    private String idempotencyKey(
        UUID runId,
        String jobKey,
        List<String> targetedInstrumentKeys
    ) {
        String key = "manual-" + runId + "-" + jobKey;
        if (targetedInstrumentKeys == null) {
            return key;
        }
        String selectionFingerprint = UUID.nameUUIDFromBytes(
            String.join("\n", targetedInstrumentKeys).getBytes(StandardCharsets.UTF_8)
        ).toString();
        return key + "-" + selectionFingerprint;
    }

    private void runJob(String jobKey, List<String> targetedInstrumentKeys) {
        if ("equity-summary-publication".equals(jobKey)) {
            publication.publish();
        } else if ("equity-history-attestation".equals(jobKey)) {
            pipeline.attestCanonicalHistory();
        } else if (targetedInstrumentKeys != null) {
            pipeline.executeScheduled(jobKey, targetedInstrumentKeys);
        } else {
            pipeline.executeScheduled(jobKey);
        }
    }
}
