package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.model.ScheduledJobDefinition;
import com.investiq.scheduling.model.SchedulerStatusResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Service
public class JobExecutionCoordinator {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(JobExecutionCoordinator.class);

    public static final String LEGACY_DATA_MIGRATION_JOB_KEY = "legacy-data-migration";
    public static final String LEGACY_HISTORY_RECONCILIATION_JOB_KEY =
        "legacy-instrument-history-reconciliation";
    public static final String SCHEDULED_PIPELINE_LEASE_KEY =
        "investiq-scheduled-market-data-pipeline";
    public static final String SCHEDULED_MACRO_LEASE_KEY =
        "investiq-scheduled-macro-context";

    private static final Duration LEASE_DURATION = Duration.ofHours(1);
    private static final Duration LEASE_HEARTBEAT_INTERVAL = Duration.ofMinutes(15);
    private static final Set<JobExecutionState> SCHEDULER_SKIP_STATES = Set.of(
        JobExecutionState.SKIPPED_OVERLAP,
        JobExecutionState.SKIPPED_MARKET_CLOSED,
        JobExecutionState.SKIPPED_CALENDAR_UNKNOWN,
        JobExecutionState.SKIPPED_DEPENDENCY
    );
    private static final Set<String> MANUAL_ONLY_JOB_KEYS =
        Set.of(
            LEGACY_HISTORY_RECONCILIATION_JOB_KEY,
            "equity-history-attestation"
        );
    private static final Set<String> NON_EXECUTABLE_JOB_KEYS = Set.of(
        "technical-features",
        "jev-decisions",
        "market-data-cache-sync",
        "market-data-refresh"
    );
    private static final List<JobSpec> PIPELINE_JOBS = List.of(
        new JobSpec("instrument-catalog-sync", "Synchronize exchange instrument catalogs", "0 30 0 * * MON-FRI"),
        new JobSpec("equity-history-sync", "Synchronize daily equity candles", "0 0 1 * * MON-FRI"),
        new JobSpec(
            "equity-history-attestation",
            "Validate persisted canonical equity history without provider requests",
            "Disabled"
        ),
        new JobSpec("equity-fundamentals-sync", "Synchronize equity fundamentals", "0 45 0 * * MON-FRI"),
        new JobSpec("market-quotes-sync", "Synchronize market quotes", "0 */3 9-15 * * MON-FRI"),
        new JobSpec("macro-context-sync", "Synchronize macro market context", "0 0 1 */5 * *"),
        new JobSpec(
            "technical-features",
            "Integrated into equity summary publication; no standalone execution",
            "Disabled"
        ),
        new JobSpec(
            "jev-decisions",
            "Integrated into equity summary publication; no standalone execution",
            "Disabled"
        ),
        new JobSpec("upstox-options-enrichment-sync", "Synchronize Upstox derivatives enrichment", "0 0 2 * * SUN"),
        new JobSpec("yahoo-research-enrichment-sync", "Synchronize Yahoo research enrichment", "0 0 2 * * SUN"),
        new JobSpec(
            "equity-priority-stage3-enrichment",
            "Refresh priority Stage 3 equity enrichment",
            "0 */15 8-16 * * MON-FRI"
        ),
        new JobSpec("equity-summary-publication", "Publish consistent equity summaries", "0 5 16 * * MON-FRI"),
        new JobSpec(
            LEGACY_HISTORY_RECONCILIATION_JOB_KEY,
            "Reconcile legacy-only equity history on explicit operator confirmation",
            "Disabled"
        ),
        new JobSpec("market-data-cache-sync", "No supported cache-sync adapter; disabled", "Disabled"),
        new JobSpec("market-data-refresh", "No supported market-data-refresh adapter; disabled", "Disabled")
    );

    private record JobSpec(String key, String description, String defaultCron) { }

    public record ExecutionGate(
        JobExecutionState skippedState,
        String errorCode
    ) {
        public ExecutionGate {
            if (skippedState == null || !SCHEDULER_SKIP_STATES.contains(skippedState)
                || errorCode == null || errorCode.isBlank()) {
                throw new IllegalArgumentException("A valid scheduler skip gate is required.");
            }
        }
    }

    public static final class DuplicateExecutionException extends IllegalStateException {
        public DuplicateExecutionException(String jobKey) {
            super("A manual execution already exists for " + jobKey + ".");
        }
    }

    public static List<String> coordinatedJobKeys() {
        return PIPELINE_JOBS.stream()
            .map(JobSpec::key)
            .filter(jobKey -> !NON_EXECUTABLE_JOB_KEYS.contains(jobKey))
            .filter(jobKey -> !MANUAL_ONLY_JOB_KEYS.contains(jobKey))
            .toList();
    }

    private final JobExecutionRepository repository;
    private final Clock clock;
    private final boolean schedulerEnabled;
    private final boolean manualExecutionEnabled;
    private final boolean localFailureLoggingEnabled;
    private final Map<String, ScheduledJobDefinition> definitions;
    private final long retryBackoffMillis;

    @Autowired
    public JobExecutionCoordinator(
        JobExecutionRepository repository,
        Clock clock,
        @Value("${investiq.scheduling.enabled:false}") boolean schedulerEnabled,
        @Value("${investiq.scheduling.timezone:Asia/Kolkata}") String timezone,
        @Value("${investiq.scheduling.retry-backoff-ms:1000}") long retryBackoffMillis,
        Environment environment,
        @Value("${investiq.logging.pipeline-failures-enabled:false}")
            boolean pipelineFailureLoggingEnabled
    ) {
        this.repository = repository;
        this.clock = clock;
        this.schedulerEnabled = schedulerEnabled;
        if (retryBackoffMillis < 0) {
            throw new IllegalArgumentException("Retry backoff must not be negative.");
        }
        this.retryBackoffMillis = retryBackoffMillis;
        String executionStore = environment.getProperty(
            "investiq.scheduling.execution-store",
            "memory"
        );
        this.manualExecutionEnabled = schedulerEnabled
            ? false
            : environment.getProperty(
                "investiq.scheduling.manual.enabled",
                Boolean.class,
                false
            );
        this.localFailureLoggingEnabled = pipelineFailureLoggingEnabled
            && (environment.acceptsProfiles(Profiles.of("local"))
                || Set.of(environment.getDefaultProfiles()).contains("local"));
        if (schedulerEnabled) {
            repository.recoverExpiredRunningExecutions(clock.instant());
        }
        if (schedulerEnabled
            && !environment.acceptsProfiles(Profiles.of("local"))
            && !"turso".equalsIgnoreCase(executionStore)) {
            throw new IllegalStateException(
                "Scheduled jobs outside the local profile require the durable Turso execution store."
            );
        }
        Map<String, ScheduledJobDefinition> configured = new java.util.LinkedHashMap<>();
        for (JobSpec spec : PIPELINE_JOBS) {
            String prefix = "investiq.scheduling.jobs." + spec.key() + ".";
            boolean explicitlyEnabled = environment.getProperty(
                prefix + "enabled",
                Boolean.class,
                false
            );
            boolean quotePublicationDependency =
                spec.key().equals("equity-summary-publication")
                    && environment.getProperty(
                        "investiq.scheduling.jobs.market-quotes-sync.enabled",
                        Boolean.class,
                        false
                    );
            boolean enabled = schedulerEnabled
                        && !NON_EXECUTABLE_JOB_KEYS.contains(spec.key())
                && (explicitlyEnabled || quotePublicationDependency);
            String cron = environment.getProperty(prefix + "cron", spec.defaultCron());
            int maxAttempts = environment.getProperty(
                prefix + "max-attempts",
                Integer.class,
                3
            );
            configured.put(spec.key(), new ScheduledJobDefinition(
                spec.key(),
                spec.description(),
                enabled,
                cron,
                timezone,
                maxAttempts
            ));
        }
        definitions = Map.copyOf(configured);
    }

    public JobExecutionCoordinator(
        JobExecutionRepository repository,
        Clock clock,
        boolean schedulerEnabled,
        String timezone,
        long retryBackoffMillis,
        Environment environment
    ) {
        this(
            repository,
            clock,
            schedulerEnabled,
            timezone,
            retryBackoffMillis,
            environment,
            false
        );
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
        this.manualExecutionEnabled = false;
        this.localFailureLoggingEnabled = false;
        this.retryBackoffMillis = 0;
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
                ? "Only enabled jobs with configured adapters and durable execution are scheduled."
                : "Java scheduling is disabled; no jobs are running."
        );
    }

    public JobExecution execute(
        String jobKey,
        String idempotencyKey,
        JobTask task
    ) {
        return execute(jobKey, idempotencyKey, task, false, false);
    }

    public JobExecution executeScheduled(
        String jobKey,
        String idempotencyKey,
        List<String> conflictLeaseKeys,
        Supplier<ExecutionGate> gate,
        JobTask task
    ) {
        ScheduledJobDefinition definition = definition(jobKey);
        if (!schedulerEnabled || !definition.enabled()
            || NON_EXECUTABLE_JOB_KEYS.contains(jobKey)) {
            return terminal(
                definition,
                idempotencyKey,
                JobExecutionState.DISABLED,
                0,
                null,
                null
            );
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()
            || conflictLeaseKeys == null || conflictLeaseKeys.isEmpty()
            || conflictLeaseKeys.stream().anyMatch(key -> key == null || key.isBlank())
            || gate == null || task == null) {
            throw new IllegalArgumentException(
                "A scheduled execution requires an idempotency key, conflict leases, "
                    + "gate, and task."
            );
        }

        repository.recoverExpiredRunningExecutions(jobKey, clock.instant());
        Optional<JobExecution> previous =
            repository.findByIdempotencyKey(jobKey, idempotencyKey);
        if (previous.isPresent()) {
            return previous.get();
        }

        List<DurableJobLease> acquiredLeases = new ArrayList<>();
        try {
            for (String leaseKey : conflictLeaseKeys.stream().distinct().sorted().toList()) {
                Optional<DurableJobLease> acquiredLease = DurableJobLease.tryAcquire(
                    repository,
                    clock,
                    leaseKey,
                    UUID.randomUUID().toString(),
                    LEASE_DURATION,
                    LEASE_HEARTBEAT_INTERVAL,
                    Thread.currentThread()
                );
                if (acquiredLease.isEmpty()) {
                    return skipScheduled(
                        jobKey,
                        skippedIdempotencyKey(
                            idempotencyKey,
                            "CONFLICTING_PIPELINE_JOB_ACTIVE"
                        ),
                        JobExecutionState.SKIPPED_OVERLAP,
                        "CONFLICTING_PIPELINE_JOB_ACTIVE"
                    );
                }
                acquiredLeases.add(acquiredLease.get());
            }
            assertLeasesOwned(acquiredLeases);
            repository.recoverExpiredRunningExecutions(jobKey, clock.instant());
            Optional<JobExecution> existing =
                repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
            ExecutionGate blocked = gate.get();
            if (blocked != null) {
                assertLeasesOwned(acquiredLeases);
                return skipScheduled(
                    jobKey,
                    skippedIdempotencyKey(idempotencyKey, blocked.errorCode()),
                    blocked.skippedState(),
                    blocked.errorCode()
                );
            }
            assertLeasesOwned(acquiredLeases);
            JobExecution execution = execute(jobKey, idempotencyKey, task, false, false);
            assertLeasesOwned(acquiredLeases);
            return execution;
        } finally {
            for (int index = acquiredLeases.size() - 1; index >= 0; index--) {
                acquiredLeases.get(index).close();
            }
        }
    }

    private void assertLeasesOwned(List<DurableJobLease> leases) {
        for (DurableJobLease lease : leases) {
            lease.assertOwned();
        }
    }

    private String skippedIdempotencyKey(String idempotencyKey, String reason) {
        String reasonKey = UUID.nameUUIDFromBytes(
            reason.getBytes(StandardCharsets.UTF_8)
        ).toString();
        return idempotencyKey + "-skipped-" + reasonKey;
    }

    JobExecution executeManually(
        String jobKey,
        String idempotencyKey,
        JobTask task
    ) {
        if (!manualExecutionEnabled || schedulerEnabled) {
            throw new IllegalStateException(
                "Manual pipeline execution is disabled or automatic scheduling is active."
            );
        }
        if (NON_EXECUTABLE_JOB_KEYS.contains(jobKey)) {
            throw new IllegalArgumentException("The requested job has no standalone adapter.");
        }
        return execute(jobKey, idempotencyKey, task, true, false);
    }

    JobExecution executeManuallyOnce(
        String jobKey,
        String idempotencyKey,
        JobTask task
    ) {
        if (!manualExecutionEnabled || schedulerEnabled) {
            throw new IllegalStateException(
                "Manual pipeline execution is disabled or automatic scheduling is active."
            );
        }
        if (NON_EXECUTABLE_JOB_KEYS.contains(jobKey)) {
            throw new IllegalArgumentException("The requested job has no standalone adapter.");
        }
        return execute(jobKey, idempotencyKey, task, true, true);
    }

    public JobExecution skipMarketClosed(String jobKey, String idempotencyKey) {
        return skipScheduled(
            jobKey,
            idempotencyKey,
            JobExecutionState.SKIPPED_MARKET_CLOSED,
            "MARKET_CLOSED"
        );
    }

    public JobExecution skipScheduled(
        String jobKey,
        String idempotencyKey,
        JobExecutionState skippedState,
        String errorCode
    ) {
        ScheduledJobDefinition definition = definition(jobKey);
        if (idempotencyKey == null || idempotencyKey.isBlank()
            || !SCHEDULER_SKIP_STATES.contains(skippedState)
            || errorCode == null || errorCode.isBlank()) {
            throw new IllegalArgumentException(
                "A scheduler skip requires a key, skip state, and reason."
            );
        }
        Optional<JobExecution> existing =
            repository.findByIdempotencyKey(jobKey, idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        String executionId = UUID.randomUUID().toString();
        Optional<DurableJobLease> acquiredLease = DurableJobLease.tryAcquire(
            repository,
            clock,
            jobKey,
            executionId,
            LEASE_DURATION,
            LEASE_HEARTBEAT_INTERVAL,
            Thread.currentThread()
        );
        if (acquiredLease.isEmpty()) {
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
            JobExecution overlap = terminal(
                definition,
                idempotencyKey,
                JobExecutionState.SKIPPED_OVERLAP,
                0,
                null,
                "ACTIVE_JOB_EXECUTION",
                executionId
            );
            repository.save(overlap);
            return overlap;
        }

        try (DurableJobLease lease = acquiredLease.get()) {
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                return existing.get();
            }
            lease.assertOwned();
            JobExecution skipped = terminal(
                definition,
                idempotencyKey,
                skippedState,
                0,
                null,
                errorCode,
                executionId
            );
            repository.save(skipped);
            return skipped;
        }
    }

    private JobExecution execute(
        String jobKey,
        String idempotencyKey,
        JobTask task,
        boolean manual,
        boolean rejectExisting
    ) {
        ScheduledJobDefinition definition = definition(jobKey);
        if (!manual && (!schedulerEnabled || !definition.enabled()
            || NON_EXECUTABLE_JOB_KEYS.contains(jobKey))) {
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
        repository.recoverExpiredRunningExecutions(jobKey, clock.instant());
        var existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
        if (existing.isPresent()) {
            if (rejectExisting) {
                throw new DuplicateExecutionException(jobKey);
            }
            return existing.get();
        }

        String executionId = UUID.randomUUID().toString();
        Optional<DurableJobLease> acquiredLease = DurableJobLease.tryAcquire(
            repository,
            clock,
            jobKey,
            executionId,
            LEASE_DURATION,
            LEASE_HEARTBEAT_INTERVAL,
            Thread.currentThread()
        );
        if (acquiredLease.isEmpty()) {
            repository.recoverExpiredRunningExecutions(jobKey, clock.instant());
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                if (rejectExisting) {
                    throw new DuplicateExecutionException(jobKey);
                }
                return existing.get();
            }
            Instant now = clock.instant();
            JobExecution overlap = new JobExecution(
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
            repository.save(overlap);
            return overlap;
        }
        DurableJobLease lease = acquiredLease.get();
        Map<String, String> previousMdc = localFailureLoggingEnabled
            ? MDC.getCopyOfContextMap()
            : null;

        try {
            if (localFailureLoggingEnabled) {
                MDC.put("jobKey", jobKey);
                MDC.put("executionId", executionId);
            }
            repository.recoverExpiredRunningExecutions(jobKey, clock.instant());
            existing = repository.findByIdempotencyKey(jobKey, idempotencyKey);
            if (existing.isPresent()) {
                if (rejectExisting) {
                    throw new DuplicateExecutionException(jobKey);
                }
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
                if (localFailureLoggingEnabled) {
                    MDC.put("attempt", Integer.toString(attempt));
                }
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
                    lease.assertOwned();
                    task.run();
                    lease.assertOwned();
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
                    logPipelineFailure(
                        jobKey,
                        executionId,
                        attempt,
                        definition.maxAttempts(),
                        exception,
                        attempt == definition.maxAttempts()
                    );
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
                    try {
                        sleepBeforeRetry(attempt, lease, exception.retryAfter());
                    } catch (RuntimeException leaseFailure) {
                        logPipelineFailure(
                            jobKey,
                            executionId,
                            attempt,
                            definition.maxAttempts(),
                            leaseFailure,
                            true
                        );
                        execution = terminal(
                            definition,
                            idempotencyKey,
                            JobExecutionState.FAILED,
                            attempt,
                            startedAt,
                            "LEASE_LOST",
                            executionId
                        );
                        repository.save(execution);
                        throw leaseFailure;
                    }
                } catch (RuntimeException exception) {
                    logPipelineFailure(
                        jobKey,
                        executionId,
                        attempt,
                        definition.maxAttempts(),
                        exception,
                        true
                    );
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
            if (localFailureLoggingEnabled) {
                if (previousMdc == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(previousMdc);
                }
            }
            lease.close();
        }
    }

    private void logPipelineFailure(
        String jobKey,
        String executionId,
        int attempt,
        int maxAttempts,
        Throwable failure,
        boolean terminalFailure
    ) {
        if (!localFailureLoggingEnabled) {
            return;
        }
        Throwable rootCause = rootCause(failure);
        String message = "pipeline_job_failure jobKey={} executionId={} attempt={} "
            + "maxAttempts={} exceptionType={} rootCauseType={} stackTrace={}";
        Object[] arguments = {
            jobKey,
            executionId,
            attempt,
            maxAttempts,
            failure.getClass().getName(),
            rootCause.getClass().getName(),
            stackTraceWithoutMessages(failure)
        };
        if (terminalFailure) {
            LOGGER.error(message, arguments);
        } else {
            LOGGER.warn(message, arguments);
        }
    }

    private static Throwable rootCause(Throwable failure) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(
            new IdentityHashMap<>()
        );
        Throwable current = failure;
        while (current.getCause() != null && visited.add(current)) {
            current = current.getCause();
        }
        return current;
    }

    private static String stackTraceWithoutMessages(Throwable failure) {
        StringBuilder trace = new StringBuilder();
        Set<Throwable> visited = java.util.Collections.newSetFromMap(
            new IdentityHashMap<>()
        );
        Throwable current = failure;
        while (current != null && visited.add(current)) {
            if (trace.length() > 0) {
                trace.append(System.lineSeparator()).append("Caused by: ");
            }
            trace.append(current.getClass().getName());
            for (StackTraceElement frame : current.getStackTrace()) {
                trace.append(System.lineSeparator()).append("\tat ").append(frame);
            }
            current = current.getCause();
        }
        return trace.toString();
    }

    private void sleepBeforeRetry(
        int attempt,
        DurableJobLease lease,
        Duration retryAfter
    ) {
        if (retryBackoffMillis == 0 && retryAfter == null) {
            lease.assertOwned();
            return;
        }
        long backoff = Math.min(
            30_000,
            Math.min(retryBackoffMillis, 30_000)
                * (1L << Math.min(attempt - 1, 10))
        );
        long requestedDelay = retryAfter == null
            ? 0
            : retryAfter.compareTo(Duration.ofSeconds(60)) > 0
                ? 60_000
                : Math.max(0, retryAfter.toMillis());
        long delay = Math.max(backoff, requestedDelay);
        try {
            Thread.sleep(delay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Scheduled job retry was interrupted.", exception);
        }
        lease.assertOwned();
    }

    private JobStatusResponse statusFor(ScheduledJobDefinition definition) {
        boolean executable = !NON_EXECUTABLE_JOB_KEYS.contains(definition.jobKey());
        JobExecution latest = executable
            ? repository.findLatest(definition.jobKey()).orElse(null)
            : null;
        JobExecutionState state = !executable
            ? JobExecutionState.DISABLED
            : latest == null
                ? definition.enabled() ? JobExecutionState.IDLE : JobExecutionState.DISABLED
                : latest.state();
        return new JobStatusResponse(
            definition.jobKey(),
            definition.description(),
            state,
            executable && definition.enabled(),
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
