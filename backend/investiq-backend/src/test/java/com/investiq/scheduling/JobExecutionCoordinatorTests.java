package com.investiq.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
            )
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
            environment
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
