package com.investiq.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.model.ScheduledJobDefinition;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.DurableJobLease;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.JobRetriesExhaustedException;
import com.investiq.scheduling.service.RetryableJobException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

class JobExecutionCoordinatorTests {
    private static final ScheduledJobDefinition ENABLED_JOB =
        new ScheduledJobDefinition(
            "test-job",
            "Test job",
            true,
            "Manual trigger only",
            "Asia/Kolkata",
            3
        );

    @Test
    void retriesTransientFailuresAndReturnsPriorSuccessForDuplicateKey() {
        var repository = new InMemoryJobExecutionRepository();
        var coordinator = coordinator(repository, true, ENABLED_JOB);
        var attempts = new AtomicInteger();

        var successful = coordinator.execute("test-job", "batch-1", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw new RetryableJobException("temporary");
            }
        });
        var duplicate = coordinator.execute(
            "test-job",
            "batch-1",
            () -> attempts.incrementAndGet()
        );

        assertThat(successful.state()).isEqualTo(JobExecutionState.SUCCEEDED);
        assertThat(successful.attempt()).isEqualTo(2);
        assertThat(duplicate.executionId()).isEqualTo(successful.executionId());
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void logsLocalPipelineFailureWithExecutionContextAndSafeStackTrace() {
        var repository = new InMemoryJobExecutionRepository();
        var environment = new MockEnvironment();
        environment.setDefaultProfiles("local");
        environment.setProperty("investiq.logging.pipeline-failures-enabled", "true");
        environment.setProperty(
            "investiq.scheduling.jobs.equity-history-sync.enabled",
            "true"
        );
        var coordinator = new JobExecutionCoordinator(
            repository,
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC),
            true,
            "Asia/Kolkata",
            0,
            environment,
            true
        );
        Logger logger = (Logger) LoggerFactory.getLogger(JobExecutionCoordinator.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThatThrownBy(() -> coordinator.execute(
                "equity-history-sync",
                "logging-run",
                () -> {
                    throw new IllegalStateException(
                        "unsafe-test-message",
                        new IllegalArgumentException("unsafe-cause-message")
                    );
                }
            )).isInstanceOf(IllegalStateException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        ILoggingEvent event = appender.list.stream()
            .filter(entry -> entry.getFormattedMessage().contains("pipeline_job_failure"))
            .findFirst()
            .orElseThrow();
        assertThat(event.getFormattedMessage())
            .contains(
                "jobKey=equity-history-sync",
                "executionId=",
                "attempt=1",
                "exceptionType=java.lang.IllegalStateException",
                "rootCauseType=java.lang.IllegalArgumentException",
                "JobExecutionCoordinatorTests"
            )
            .doesNotContain("unsafe-test-message", "unsafe-cause-message");
        assertThat(event.getMDCPropertyMap())
            .containsEntry("jobKey", "equity-history-sync")
            .containsEntry("attempt", "1");
        assertThat(event.getMDCPropertyMap().get("executionId")).isNotBlank();
    }

    @Test
    void doesNotLogDetailedPipelineFailuresOutsideLocalProfile() {
        var coordinator = new JobExecutionCoordinator(
            new InMemoryJobExecutionRepository(),
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC),
            true,
            "Asia/Kolkata",
            0,
            new MockEnvironment()
                .withProperty("investiq.scheduling.execution-store", "turso")
                .withProperty(
                    "investiq.scheduling.jobs.equity-history-sync.enabled",
                    "true"
                ),
            false
        );
        Logger logger = (Logger) LoggerFactory.getLogger(JobExecutionCoordinator.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);

        try {
            assertThatThrownBy(() -> coordinator.execute(
                "equity-history-sync",
                "non-local-logging-run",
                () -> {
                    throw new IllegalStateException("failure");
                }
            )).isInstanceOf(IllegalStateException.class);
            assertThat(appender.list).isEmpty();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void honorsBoundedProviderRetryAfterBeforeRetrying() {
        var coordinator = coordinator(
            new InMemoryJobExecutionRepository(),
            true,
            ENABLED_JOB
        );
        var attempts = new AtomicInteger();

        var result = coordinator.execute("test-job", "retry-after", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw new RetryableJobException(
                    "provider temporarily unavailable",
                    new IllegalStateException("synthetic response"),
                    Duration.ofMillis(1)
                );
            }
        });

        assertThat(result.state()).isEqualTo(JobExecutionState.SUCCEEDED);
        assertThat(result.attempt()).isEqualTo(2);
    }

    @Test
    void preventsOverlappingRunsForTheSameJob() throws Exception {
        var coordinator = coordinator(
            new InMemoryJobExecutionRepository(),
            true,
            ENABLED_JOB
        );
        var enteredTask = new CountDownLatch(1);
        var releaseTask = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> coordinator.execute(
                "test-job",
                "batch-first",
                () -> {
                    enteredTask.countDown();
                    try {
                        if (!releaseTask.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Test task timed out.");
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Test task was interrupted.", exception);
                    }
                }
            ));
            assertThat(enteredTask.await(5, TimeUnit.SECONDS)).isTrue();

            var overlap = coordinator.execute(
                "test-job",
                "batch-second",
                () -> {
                    throw new AssertionError("Overlapping task must not run.");
                }
            );
            releaseTask.countDown();

            assertThat(overlap.state()).isEqualTo(JobExecutionState.SKIPPED_OVERLAP);
            assertThat(first.get(5, TimeUnit.SECONDS).state())
                .isEqualTo(JobExecutionState.SUCCEEDED);
        } finally {
            releaseTask.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void recordsRetryExhaustionAndDoesNotRunDisabledJobs() {
        var repository = new InMemoryJobExecutionRepository();
        var enabledCoordinator = coordinator(repository, true, ENABLED_JOB);
        assertThatThrownBy(() -> enabledCoordinator.execute(
            "test-job",
            "batch-failure",
            () -> {
                throw new RetryableJobException("temporary");
            }
        )).isInstanceOf(JobRetriesExhaustedException.class);
        assertThat(repository.findLatest("test-job").orElseThrow().state())
            .isEqualTo(JobExecutionState.FAILED);

        var disabledCoordinator = coordinator(
            new InMemoryJobExecutionRepository(),
            false,
            new ScheduledJobDefinition(
                "market-data-refresh",
                "Market-data refresh",
                false,
                "No trigger",
                "Asia/Kolkata",
                3
            )
        );
        var disabled = disabledCoordinator.execute(
            "market-data-refresh",
            "batch-disabled",
            () -> {
                throw new AssertionError("Disabled job must not run.");
            }
        );
        assertThat(disabled.state()).isEqualTo(JobExecutionState.DISABLED);
    }

    @Test
    void pipelineSchedulesRemainDisabledWithoutGlobalEnablement() {
        var coordinator = new JobExecutionCoordinator(
            new InMemoryJobExecutionRepository(),
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC),
            false,
            "Asia/Kolkata",
            0,
            new MockEnvironment().withProperty(
                "investiq.scheduling.jobs.market-quotes-sync.enabled",
                "true"
            ),
            false
        );

        assertThat(coordinator.status().enabled()).isFalse();
        assertThat(coordinator.status().jobs())
            .allSatisfy(job -> assertThat(job.enabled()).isFalse());
    }

    @Test
    void integratedAndUnsupportedJobsStayDisabledEvenWhenConfigured() {
        List<String> nonExecutableKeys = List.of(
            "technical-features",
            "jev-decisions",
            "market-data-cache-sync",
            "market-data-refresh"
        );
        List<String> expectedExecutableKeys = List.of(
            "instrument-catalog-sync",
            "equity-history-sync",
            "equity-fundamentals-sync",
            "market-quotes-sync",
            "macro-context-sync",
            "upstox-options-enrichment-sync",
            "yahoo-research-enrichment-sync",
            "equity-priority-stage3-enrichment",
            "equity-summary-publication"
        );
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("local");
        for (String jobKey : List.of(
            "instrument-catalog-sync",
            "equity-history-sync",
            "equity-fundamentals-sync",
            "market-quotes-sync",
            "macro-context-sync",
            "upstox-options-enrichment-sync",
            "yahoo-research-enrichment-sync",
            "equity-priority-stage3-enrichment",
            "technical-features",
            "jev-decisions",
            "equity-summary-publication",
            "market-data-cache-sync",
            "market-data-refresh"
        )) {
            environment.setProperty("investiq.scheduling.jobs." + jobKey + ".enabled", "true");
        }
        var coordinator = new JobExecutionCoordinator(
            new InMemoryJobExecutionRepository(),
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC),
            true,
            "Asia/Kolkata",
            0,
            environment,
            false
        );

        var jobs = coordinator.status().jobs();
        assertThat(jobs)
            .filteredOn(job -> nonExecutableKeys.contains(job.jobKey()))
            .hasSize(nonExecutableKeys.size())
            .allSatisfy(job -> {
                assertThat(job.enabled()).isFalse();
                assertThat(job.state()).isEqualTo(JobExecutionState.DISABLED);
            });
        assertThat(jobs)
            .filteredOn(job -> job.enabled())
            .extracting(job -> job.jobKey())
            .containsExactlyInAnyOrderElementsOf(expectedExecutableKeys);
        assertSchedule(jobs, "instrument-catalog-sync", "0 30 0 * * MON-FRI");
        assertSchedule(jobs, "equity-fundamentals-sync", "0 45 0 * * MON-FRI");
        assertSchedule(jobs, "equity-history-sync", "0 0 1 * * MON-FRI");
        assertSchedule(jobs, "market-quotes-sync", "0 */3 9-15 * * MON-FRI");
        assertSchedule(
            jobs,
            "equity-priority-stage3-enrichment",
            "0 */15 8-16 * * MON-FRI"
        );
        for (String jobKey : nonExecutableKeys) {
            assertThat(coordinator.execute(
                jobKey,
                "unsupported-" + jobKey,
                () -> {
                    throw new AssertionError("Non-executable job must not run.");
                }
            ).state()).isEqualTo(JobExecutionState.DISABLED);
        }
    }

    private void assertSchedule(
        List<JobStatusResponse> jobs,
        String jobKey,
        String expectedCron
    ) {
        assertThat(jobs)
            .filteredOn(job -> job.jobKey().equals(jobKey))
            .singleElement()
            .satisfies(job -> assertThat(job.scheduleDescription()).isEqualTo(expectedCron));
    }

    @Test
    void durableLeaseIsExclusiveAndReleasesOnlyItsOwner() {
        var repository = new InMemoryJobExecutionRepository();
        var clock = Clock.fixed(
            Instant.parse("2026-11-16T10:00:00Z"),
            ZoneOffset.UTC
        );
        var first = DurableJobLease.tryAcquire(
            repository,
            clock,
            "equity-publication:NSE",
            "owner-1",
            Duration.ofHours(1),
            Duration.ofMinutes(5),
            null
        ).orElseThrow();

        assertThat(DurableJobLease.tryAcquire(
            repository,
            clock,
            "equity-publication:NSE",
            "owner-2",
            Duration.ofHours(1),
            Duration.ofMinutes(5),
            null
        )).isEmpty();
        first.assertOwned();
        first.close();

        var second = DurableJobLease.tryAcquire(
            repository,
            clock,
            "equity-publication:NSE",
            "owner-2",
            Duration.ofHours(1),
            Duration.ofMinutes(5),
            null
        ).orElseThrow();
        second.close();
    }

    @Test
    void recoversSupersededExecutionButPreservesTheCurrentLeaseOwner() {
        var repository = new InMemoryJobExecutionRepository();
        Instant oldStartedAt = Instant.parse("2026-11-16T09:00:00Z");
        Instant currentStartedAt = Instant.parse("2026-11-16T09:01:00Z");
        repository.save(runningExecution("owner-old", "old-run", oldStartedAt));
        assertThat(repository.tryAcquire("test-job", "owner-current")).isTrue();
        repository.save(runningExecution("owner-current", "current-run", currentStartedAt));

        var result = coordinator(repository, true, ENABLED_JOB).execute(
            "test-job",
            "overlapping-run",
            () -> {
                throw new AssertionError("A held lease must prevent another task.");
            }
        );

        assertThat(result.state()).isEqualTo(JobExecutionState.SKIPPED_OVERLAP);
        assertThat(repository.findByIdempotencyKey("test-job", "old-run"))
            .get()
            .satisfies(execution -> {
                assertThat(execution.state()).isEqualTo(JobExecutionState.FAILED);
                assertThat(execution.errorCode()).isEqualTo("INTERRUPTED_LEASE_EXPIRED");
            });
        assertThat(repository.findByIdempotencyKey("test-job", "current-run"))
            .get()
            .satisfies(execution ->
                assertThat(execution.state()).isEqualTo(JobExecutionState.RUNNING));
    }

    @Test
    void recoveryPreservesRunningExecutionWithMatchingActiveLease() {
        var repository = new InMemoryJobExecutionRepository();
        JobExecution active = runningExecution(
            "active-owner",
            "active-run",
            Instant.parse("2026-11-16T09:00:00Z")
        );
        assertThat(repository.tryAcquire("test-job", active.executionId())).isTrue();
        repository.save(active);

        repository.recoverExpiredRunningExecutions(
            "test-job",
            Instant.parse("2026-11-16T10:00:00Z")
        );

        assertThat(repository.findByIdempotencyKey("test-job", "active-run"))
            .contains(active);
    }

    @Test
    void recoveryMarksExecutionWithReleasedLeaseAsInterrupted() {
        var repository = new InMemoryJobExecutionRepository();
        JobExecution orphan = runningExecution(
            "expired-owner",
            "expired-run",
            Instant.parse("2026-11-16T09:00:00Z")
        );
        assertThat(repository.tryAcquire("test-job", orphan.executionId())).isTrue();
        repository.save(orphan);
        repository.release("test-job", orphan.executionId());

        repository.recoverExpiredRunningExecutions(
            "test-job",
            Instant.parse("2026-11-16T10:00:00Z")
        );

        assertThat(repository.findByIdempotencyKey("test-job", "expired-run"))
            .get()
            .satisfies(execution -> {
                assertThat(execution.state()).isEqualTo(JobExecutionState.FAILED);
                assertThat(execution.errorCode()).isEqualTo("INTERRUPTED_LEASE_EXPIRED");
            });
    }

    @Test
    void recoveryPreservesSuccessfulExecution() {
        var repository = new InMemoryJobExecutionRepository();
        JobExecution successful = new JobExecution(
            "successful-owner",
            "test-job",
            "successful-run",
            JobExecutionState.SUCCEEDED,
            1,
            3,
            Instant.parse("2026-11-16T09:00:00Z"),
            Instant.parse("2026-11-16T09:01:00Z"),
            null
        );
        repository.save(successful);

        repository.recoverExpiredRunningExecutions(
            "test-job",
            Instant.parse("2026-11-16T10:00:00Z")
        );

        assertThat(repository.findByIdempotencyKey("test-job", "successful-run"))
            .contains(successful);
    }

    @Test
    void recoveryIsIdempotentAndCannotOverwriteTerminalState() {
        var repository = new InMemoryJobExecutionRepository();
        repository.save(runningExecution(
            "orphan-owner",
            "orphan-run",
            Instant.parse("2026-11-16T09:00:00Z")
        ));
        Instant recoveredAt = Instant.parse("2026-11-16T10:00:00Z");

        repository.recoverExpiredRunningExecutions("test-job", recoveredAt);
        JobExecution recovered = repository.findByIdempotencyKey(
            "test-job",
            "orphan-run"
        ).orElseThrow();
        repository.recoverExpiredRunningExecutions(
            "test-job",
            recoveredAt.plusSeconds(60)
        );

        assertThat(repository.findByIdempotencyKey("test-job", "orphan-run"))
            .contains(recovered);
        assertThatThrownBy(() -> repository.save(new JobExecution(
            recovered.executionId(),
            recovered.jobKey(),
            recovered.idempotencyKey(),
            JobExecutionState.SUCCEEDED,
            recovered.attempt(),
            recovered.maxAttempts(),
            recovered.startedAt(),
            recoveredAt.plusSeconds(120),
            null
        ))).isInstanceOf(IllegalStateException.class);
    }

    private JobExecution runningExecution(
        String executionId,
        String idempotencyKey,
        Instant startedAt
    ) {
        return new JobExecution(
            executionId,
            "test-job",
            idempotencyKey,
            JobExecutionState.RUNNING,
            1,
            3,
            startedAt,
            null,
            null
        );
    }

    private JobExecutionCoordinator coordinator(
        InMemoryJobExecutionRepository repository,
        boolean enabled,
        ScheduledJobDefinition definition
    ) {
        return new JobExecutionCoordinator(
            repository,
            Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC),
            enabled,
            definition
        );
    }
}
