package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.model.ScheduledJobDefinition;
import com.investiq.scheduling.model.SchedulerStatusResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JobExecutionCoordinator {
    private final JobExecutionRepository repository;
    private final Clock clock;
    private final boolean schedulerEnabled;
    private final Map<String, ScheduledJobDefinition> definitions;

    @Autowired
    public JobExecutionCoordinator(
        JobExecutionRepository repository,
        Clock clock,
        @Value("${investiq.scheduling.enabled:false}") boolean schedulerEnabled,
        @Value("${investiq.scheduling.jobs.market-data-refresh.enabled:false}")
        boolean marketDataJobEnabled,
        @Value("${investiq.scheduling.jobs.market-data-refresh.max-attempts:3}")
        int maxAttempts,
        @Value("${investiq.scheduling.timezone:Asia/Kolkata}") String timezone
    ) {
        this.repository = repository;
        this.clock = clock;
        this.schedulerEnabled = schedulerEnabled;
        ScheduledJobDefinition marketDataRefresh = new ScheduledJobDefinition(
            "market-data-refresh",
            "Refresh cached market-data snapshots",
            schedulerEnabled && marketDataJobEnabled,
            "No trigger registered",
            timezone,
            maxAttempts
        );
        definitions = Map.of(marketDataRefresh.jobKey(), marketDataRefresh);
    }

    public JobExecutionCoordinator(
        JobExecutionRepository repository,
        Clock clock,
        boolean schedulerEnabled,
        ScheduledJobDefinition definition
    ) {
        this.repository = repository;
        this.clock = clock;
        this.schedulerEnabled = schedulerEnabled;
        definitions = Map.of(definition.jobKey(), definition);
    }

    public SchedulerStatusResponse status() {
        List<JobStatusResponse> jobs = definitions.values().stream()
            .map(this::statusFor)
            .toList();
        return new SchedulerStatusResponse(
            schedulerEnabled,
            definitions.values().stream()
                .findFirst()
                .map(ScheduledJobDefinition::timezone)
                .orElse("Asia/Kolkata"),
            jobs,
            schedulerEnabled
                ? "No scheduled triggers are registered."
                : "Java scheduling is disabled; no jobs are running."
        );
    }

    public JobExecution execute(
        String jobKey,
        String idempotencyKey,
        JobTask task
    ) {
        ScheduledJobDefinition definition = definition(jobKey);
        if (!schedulerEnabled || !definition.enabled()) {
            return terminal(
                definition,
                idempotencyKey,
                JobExecutionState.DISABLED,
                0,
                null,
                null
            );
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("A non-empty idempotency key is required.");
        }
        if (task == null) {
            throw new IllegalArgumentException("A job task is required.");
        }
        var existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        String executionId = UUID.randomUUID().toString();
        if (!repository.tryAcquire(jobKey, executionId)) {
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
            Instant now = clock.instant();
            return new JobExecution(
                executionId,
                jobKey,
                idempotencyKey,
                JobExecutionState.SKIPPED_OVERLAP,
                0,
                definition.maxAttempts(),
                now,
                now,
                null
            );
        }

        try {
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
            Instant startedAt = clock.instant();
            JobExecution execution = new JobExecution(
                executionId,
                jobKey,
                idempotencyKey,
                JobExecutionState.RUNNING,
                0,
                definition.maxAttempts(),
                startedAt,
                null,
                null
            );
            repository.save(execution);
            for (int attempt = 1; attempt <= definition.maxAttempts(); attempt++) {
                execution = new JobExecution(
                    executionId,
                    jobKey,
                    idempotencyKey,
                    JobExecutionState.RUNNING,
                    attempt,
                    definition.maxAttempts(),
                    startedAt,
                    null,
                    null
                );
                repository.save(execution);
                try {
                    task.run();
                    execution = terminal(
                        definition,
                        idempotencyKey,
                        JobExecutionState.SUCCEEDED,
                        attempt,
                        startedAt,
                        null,
                        executionId
                    );
                    repository.save(execution);
                    return execution;
                } catch (RetryableJobException exception) {
                    if (attempt == definition.maxAttempts()) {
                        execution = terminal(
                            definition,
                            idempotencyKey,
                            JobExecutionState.FAILED,
                            attempt,
                            startedAt,
                            "RETRY_EXHAUSTED",
                            executionId
                        );
                        repository.save(execution);
                        throw new JobRetriesExhaustedException(jobKey);
                    }
                } catch (RuntimeException exception) {
                    execution = terminal(
                        definition,
                        idempotencyKey,
                        JobExecutionState.FAILED,
                        attempt,
                        startedAt,
                        "JOB_EXECUTION_FAILED",
                        executionId
                    );
                    repository.save(execution);
                    throw exception;
                }
            }
            throw new IllegalStateException("Job execution ended without a terminal state.");
        } finally {
            repository.release(jobKey, executionId);
        }
    }

    private JobStatusResponse statusFor(ScheduledJobDefinition definition) {
        JobExecution latest = repository.findLatest(definition.jobKey()).orElse(null);
        JobExecutionState state = latest == null
            ? definition.enabled() ? JobExecutionState.IDLE : JobExecutionState.DISABLED
            : latest.state();
        return new JobStatusResponse(
            definition.jobKey(),
            definition.description(),
            state,
            definition.enabled(),
            definition.scheduleDescription(),
            definition.timezone(),
            definition.maxAttempts(),
            true,
            true,
            latest == null ? null : latest.startedAt(),
            latest == null ? null : latest.finishedAt(),
            latest == null ? 0 : latest.attempt(),
            latest == null ? null : latest.errorCode()
        );
    }

    private ScheduledJobDefinition definition(String jobKey) {
        ScheduledJobDefinition definition = definitions.get(jobKey);
        if (definition == null) {
            throw new IllegalArgumentException("Unknown job key.");
        }
        return definition;
    }

    private JobExecution terminal(
        ScheduledJobDefinition definition,
        String idempotencyKey,
        JobExecutionState state,
        int attempt,
        Instant startedAt,
        String errorCode
    ) {
        return terminal(
            definition,
            idempotencyKey,
            state,
            attempt,
            startedAt,
            errorCode,
            UUID.randomUUID().toString()
        );
    }

    private JobExecution terminal(
        ScheduledJobDefinition definition,
        String idempotencyKey,
        JobExecutionState state,
        int attempt,
        Instant startedAt,
        String errorCode,
        String executionId
    ) {
        Instant now = clock.instant();
        return new JobExecution(
            executionId,
            definition.jobKey(),
            idempotencyKey,
            state,
            attempt,
            definition.maxAttempts(),
            startedAt == null ? now : startedAt,
            now,
            errorCode
        );
    }
}
