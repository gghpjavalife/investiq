package com.investiq.scheduling.service;

import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.ManualPipelineExecutionRequest;
import com.investiq.scheduling.model.ManualPipelineExecutionResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
        requireAuthorized(suppliedToken);
        UUID runId = validateRequest(request);
        List<ManualPipelineExecutionResponse.JobResult> results = new ArrayList<>();
        for (String jobKey : request.jobKeys()) {
            JobExecution execution = coordinator.executeManually(
                jobKey,
                idempotencyKey(runId, jobKey),
                () -> runJob(jobKey)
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

    private void requireAuthorized(String suppliedToken) {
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
        if (!PIPELINE_ORDER.subList(0, request.jobKeys().size()).equals(request.jobKeys())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Manual pipeline stages must be an ordered prefix of the supported pipeline."
            );
        }
        return runId;
    }

    private String idempotencyKey(UUID runId, String jobKey) {
        return "manual-" + runId + "-" + jobKey;
    }

    private void runJob(String jobKey) {
        if ("equity-summary-publication".equals(jobKey)) {
            publication.publish();
        } else {
            pipeline.executeScheduled(jobKey);
        }
    }
}
