package com.investiq.scheduling.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import com.investiq.marketdata.service.MarketTradingCalendarSnapshot;
import com.investiq.marketdata.service.PriorityStage3EnrichmentService;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.service.InMemoryJobExecutionRepository;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

class MarketDataPipelineSchedulerTests {
    private static final String QUOTE_CRON = "0 */3 9-15 * * MON-FRI";
    private static final String PRIORITY_CRON = "0 */15 8-16 * * MON-FRI";
    private static final String PUBLICATION_CRON = "0 5 16 * * MON-FRI";
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-01-06T04:00:00Z"),
        ZoneOffset.UTC
    );

    @Test
    void successfulScheduledQuoteRefreshPublishesWithItsOwnIdempotencyKey() {
        Harness harness = createHarness();

        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline()).executeScheduled("market-quotes-sync");
        verify(harness.pipeline(), times(2))
            .checkpointStatusForJob("instrument-catalog-sync");
        verify(harness.pipeline(), times(2))
            .checkpointStatusForJob("equity-fundamentals-sync");
        verify(harness.pipeline(), times(2))
            .checkpointStatusForJob("equity-history-sync");
        verify(harness.publication()).publish();
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> job.jobKey().equals("equity-summary-publication"))
            .singleElement()
            .satisfies(job -> {
                assertThat(job.enabled()).isTrue();
                assertThat(job.scheduleDescription()).isEqualTo(PUBLICATION_CRON);
            });
    }

    @Test
    void incompleteUpstreamCheckpointSkipsDownstreamJob() {
        Harness harness = createHarness();
        when(harness.pipeline().checkpointStatusForJob("equity-history-sync"))
            .thenReturn("INCOMPLETE");

        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline(), times(0)).executeScheduled("market-quotes-sync");
        assertThat(jobStatus(harness, "market-quotes-sync"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_DEPENDENCY);
                assertThat(job.lastErrorCode()).isEqualTo(
                    "UPSTREAM_CHECKPOINT_NOT_SUCCEEDED:equity-history-sync:INCOMPLETE"
                );
            });
    }

    @Test
    void completedUpstreamCheckpointMakesPreviouslySkippedJobEligible() {
        Harness harness = createHarness();
        when(harness.pipeline().checkpointStatusForJob("equity-history-sync"))
            .thenReturn("INCOMPLETE");

        quoteTask(harness).getRunnable().run();
        when(harness.pipeline().checkpointStatusForJob("equity-history-sync"))
            .thenReturn("SUCCEEDED");
        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline()).executeScheduled("market-quotes-sync");
        assertThat(jobStatus(harness, "market-quotes-sync").state())
            .isEqualTo(JobExecutionState.SUCCEEDED);
    }

    @Test
    void failedUpstreamCheckpointSkipsDownstreamJob() {
        Harness harness = createHarness();
        when(harness.pipeline().checkpointStatusForJob("instrument-catalog-sync"))
            .thenReturn("FAILED");

        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline(), times(0)).executeScheduled("market-quotes-sync");
        assertThat(jobStatus(harness, "market-quotes-sync"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_DEPENDENCY);
                assertThat(job.lastErrorCode()).isEqualTo(
                    "UPSTREAM_CHECKPOINT_NOT_SUCCEEDED:instrument-catalog-sync:FAILED"
                );
            });
    }

    @Test
    void activePipelineLeaseSkipsConflictingScheduledJob() {
        Harness harness = createHarness();
        assertThat(harness.repository().tryAcquire(
            JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY,
            "active-upstream-execution"
        )).isTrue();

        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline(), times(0)).executeScheduled("market-quotes-sync");
        verify(harness.pipeline(), times(0)).checkpointStatusForJob(anyString());
        assertThat(jobStatus(harness, "market-quotes-sync"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_OVERLAP);
                assertThat(job.lastErrorCode())
                    .isEqualTo("CONFLICTING_PIPELINE_JOB_ACTIVE");
            });
    }

    @Test
    void macroJobCanRunAlongsideUnrelatedEquitySynchronization() {
        Harness harness = createHarness("macro-context-sync");
        assertThat(harness.repository().tryAcquire(
            JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY,
            "active-equity-execution"
        )).isTrue();

        harness.tasks().stream()
            .filter(task -> task.getExpression().equals("0 0 1 */5 * *"))
            .findFirst()
            .orElseThrow()
            .getRunnable()
            .run();

        verify(harness.pipeline()).executeScheduled("macro-context-sync");
        assertThat(jobStatus(harness, "macro-context-sync").state())
            .isEqualTo(JobExecutionState.SUCCEEDED);
    }

    @Test
    void publicationConflictsWithActiveMacroRefresh() {
        Harness harness = createHarness("equity-summary-publication");
        assertThat(harness.repository().tryAcquire(
            JobExecutionCoordinator.SCHEDULED_MACRO_LEASE_KEY,
            "active-macro-execution"
        )).isTrue();

        harness.tasks().stream()
            .filter(task -> task.getExpression().equals(PUBLICATION_CRON))
            .findFirst()
            .orElseThrow()
            .getRunnable()
            .run();

        verify(harness.publication(), times(0)).publish();
        assertThat(jobStatus(harness, "equity-summary-publication"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_OVERLAP);
                assertThat(job.lastErrorCode())
                    .isEqualTo("CONFLICTING_PIPELINE_JOB_ACTIVE");
            });
    }

    @Test
    void publicationReleasesFirstConflictLeaseWhenSecondLeaseIsBusy() {
        Harness harness = createHarness("equity-summary-publication");
        assertThat(harness.repository().tryAcquire(
            JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY,
            "active-equity-execution"
        )).isTrue();

        harness.tasks().stream()
            .filter(task -> task.getExpression().equals(PUBLICATION_CRON))
            .findFirst()
            .orElseThrow()
            .getRunnable()
            .run();

        assertThat(harness.repository().findActiveLeaseKeys(
            List.of(JobExecutionCoordinator.SCHEDULED_MACRO_LEASE_KEY),
            CLOCK.instant()
        )).isEmpty();
    }

    @Test
    void unknownTradingCalendarSkipsMarketSensitiveJobsWithoutCheckpointWork() {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(CLOCK);
        calendar.refresh(List.of(openCalendar(MarketExchange.NSE)));
        Harness harness = createHarness(
            calendar,
            "market-quotes-sync",
            "equity-priority-stage3-enrichment"
        );

        quoteTask(harness).getRunnable().run();
        harness.tasks().stream()
            .filter(task -> task.getExpression().equals(PRIORITY_CRON))
            .findFirst()
            .orElseThrow()
            .getRunnable()
            .run();

        verify(harness.pipeline(), times(0)).executeScheduled("market-quotes-sync");
        verify(harness.pipeline(), times(0)).checkpointStatusForJob(anyString());
        verify(harness.priorityStage3(), times(0)).run(anyString());
        assertThat(jobStatus(harness, "market-quotes-sync"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_CALENDAR_UNKNOWN);
                assertThat(job.lastErrorCode()).isEqualTo("TRADING_CALENDAR_UNKNOWN:BSE");
            });
        assertThat(jobStatus(harness, "equity-priority-stage3-enrichment"))
            .satisfies(job -> {
                assertThat(job.state()).isEqualTo(JobExecutionState.SKIPPED_CALENDAR_UNKNOWN);
                assertThat(job.lastErrorCode()).isEqualTo("TRADING_CALENDAR_UNKNOWN:BSE");
            });
    }

    @Test
    void failedQuoteRefreshDoesNotPublish() {
        Harness harness = createHarness();
        doThrow(new IllegalStateException("synthetic quote failure"))
            .when(harness.pipeline())
            .executeScheduled("market-quotes-sync");

        assertThatThrownBy(() -> quoteTask(harness).getRunnable().run())
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("synthetic quote failure");

        verify(harness.publication(), times(0)).publish();
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> job.jobKey().equals("market-quotes-sync"))
            .singleElement()
            .satisfies(job -> assertThat(job.state()).isEqualTo(JobExecutionState.FAILED));
    }

    @Test
    void confirmedClosedMarketsSkipQuotesWithoutBlockingPublication() {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(CLOCK);
        calendar.refresh(List.of(
            closedCalendar(MarketExchange.NSE),
            closedCalendar(MarketExchange.BSE)
        ));
        Harness harness = createHarness(
            calendar,
            "market-quotes-sync",
            "equity-summary-publication"
        );

        quoteTask(harness).getRunnable().run();

        verify(harness.pipeline(), times(0)).executeScheduled("market-quotes-sync");
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> job.jobKey().equals("market-quotes-sync"))
            .singleElement()
            .satisfies(job -> assertThat(job.state())
                .isEqualTo(JobExecutionState.SKIPPED_MARKET_CLOSED));

        harness.tasks().stream()
            .filter(task -> task.getExpression().equals(PUBLICATION_CRON))
            .findFirst()
            .orElseThrow()
            .getRunnable()
            .run();
        verify(harness.publication()).publish();
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> job.jobKey().equals("equity-summary-publication"))
            .singleElement()
            .satisfies(job -> assertThat(job.state()).isEqualTo(JobExecutionState.SUCCEEDED));
    }

    @Test
    void holidayIndependentHistoryAndFundamentalsJobsStillRun() {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(CLOCK);
        calendar.refresh(List.of(
            closedCalendar(MarketExchange.NSE),
            closedCalendar(MarketExchange.BSE)
        ));
        Harness harness = createHarness(
            calendar,
            "equity-history-sync",
            "equity-fundamentals-sync"
        );

        for (String jobKey : List.of("equity-history-sync", "equity-fundamentals-sync")) {
            String cron = harness.coordinator().status().jobs().stream()
                .filter(job -> job.jobKey().equals(jobKey))
                .findFirst()
                .orElseThrow()
                .scheduleDescription();
            harness.tasks().stream()
                .filter(task -> task.getExpression().equals(cron))
                .findFirst()
                .orElseThrow()
                .getRunnable()
                .run();
        }

        verify(harness.pipeline()).executeScheduled("equity-history-sync");
        verify(harness.pipeline()).executeScheduled("equity-fundamentals-sync");
    }

    @Test
    void duplicateQuoteTriggersDoNotRepeatProviderOrPublicationWork() throws Exception {
        Harness harness = createHarness();
        CountDownLatch providerStarted = new CountDownLatch(1);
        CountDownLatch finishProvider = new CountDownLatch(1);
        AtomicInteger providerCalls = new AtomicInteger();
        doAnswer(invocation -> {
            providerCalls.incrementAndGet();
            providerStarted.countDown();
            if (!finishProvider.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Synthetic quote fixture timed out.");
            }
            return 1;
        }).when(harness.pipeline()).executeScheduled("market-quotes-sync");

        CronTask quoteTask = quoteTask(harness);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(quoteTask.getRunnable());
            assertThat(providerStarted.await(5, TimeUnit.SECONDS)).isTrue();

            var duplicate = executor.submit(quoteTask.getRunnable());
            duplicate.get(5, TimeUnit.SECONDS);
            finishProvider.countDown();
            first.get(5, TimeUnit.SECONDS);
            quoteTask.getRunnable().run();
        } finally {
            finishProvider.countDown();
            executor.shutdownNow();
        }

        assertThat(providerCalls).hasValue(1);
        verify(harness.publication(), times(1)).publish();
    }

    @Test
    void integratedAndUnsupportedJobsDoNotRegisterCronTasks() {
        Harness harness = createHarness(
            "technical-features",
            "jev-decisions",
            "market-data-cache-sync",
            "market-data-refresh"
        );

        assertThat(harness.tasks()).isEmpty();
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> List.of(
                "technical-features",
                "jev-decisions",
                "market-data-cache-sync",
                "market-data-refresh"
            ).contains(job.jobKey()))
            .allSatisfy(job -> assertThat(job.enabled()).isFalse());
    }

    @Test
    void priorityStage3UsesQuarterHourTriggerAndDistinctIdempotencyBucket() {
        Harness harness = createHarness("equity-priority-stage3-enrichment");

        CronTask task = harness.tasks().stream()
            .filter(candidate -> candidate.getExpression().equals(PRIORITY_CRON))
            .findFirst()
            .orElseThrow();
        task.getRunnable().run();
        task.getRunnable().run();

        verify(harness.priorityStage3(), times(1)).run("priority-1767672000");
        assertThat(harness.coordinator().status().jobs())
            .filteredOn(job -> job.jobKey().equals("equity-priority-stage3-enrichment"))
            .singleElement()
            .satisfies(job -> {
                assertThat(job.enabled()).isTrue();
                assertThat(job.timezone()).isEqualTo("Asia/Kolkata");
            });
    }

    private Harness createHarness() {
        return createHarness("market-quotes-sync");
    }

    private Harness createHarness(String... enabledJobKeys) {
        MarketTradingCalendarService calendar = new MarketTradingCalendarService(CLOCK);
        calendar.refresh(List.of(
            openCalendar(MarketExchange.NSE),
            openCalendar(MarketExchange.BSE)
        ));
        return createHarness(calendar, enabledJobKeys);
    }

    private Harness createHarness(
        MarketTradingCalendarService tradingCalendar,
        String... enabledJobKeys
    ) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("local");
        for (String jobKey : enabledJobKeys) {
            environment.setProperty(
                "investiq.scheduling.jobs." + jobKey + ".enabled",
                "true"
            );
        }
        InMemoryJobExecutionRepository repository = new InMemoryJobExecutionRepository();
        JobExecutionCoordinator coordinator = new JobExecutionCoordinator(
            repository,
            CLOCK,
            true,
            "Asia/Kolkata",
            0,
            environment
        );
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        when(pipeline.supports(anyString())).thenReturn(true);
        when(pipeline.checkpointStatusForJob(anyString())).thenReturn("SUCCEEDED");
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        PriorityStage3EnrichmentService priorityStage3 =
            mock(PriorityStage3EnrichmentService.class);
        MarketDataPipelineScheduler scheduler = new MarketDataPipelineScheduler(
            coordinator,
            pipeline,
            publication,
            priorityStage3,
            tradingCalendar,
            CLOCK
        );
        ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();
        scheduler.configureTasks(registrar);
        return new Harness(
            coordinator,
            pipeline,
            publication,
            priorityStage3,
            registrar.getCronTaskList(),
            repository
        );
    }

    private JobStatusResponse jobStatus(Harness harness, String jobKey) {
        return harness.coordinator().status().jobs().stream()
            .filter(job -> job.jobKey().equals(jobKey))
            .findFirst()
            .orElseThrow();
    }

    private MarketTradingCalendarSnapshot openCalendar(MarketExchange exchange) {
        String sourceUrl = exchange == MarketExchange.NSE
            ? "https://www.nseindia.com/resources/exchange-communication-holidays"
            : "https://www.bseindia.com/markets/MarketInfo/DispNewNoticesCirculars.aspx";
        return new MarketTradingCalendarSnapshot(
            exchange,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            java.util.EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(),
            List.of(),
            sourceUrl,
            LocalDate.parse("2026-01-01")
        );
    }

    private MarketTradingCalendarSnapshot closedCalendar(MarketExchange exchange) {
        String sourceUrl = exchange == MarketExchange.NSE
            ? "https://www.nseindia.com/resources/exchange-communication-holidays"
            : "https://www.bseindia.com/markets/MarketInfo/DispNewNoticesCirculars.aspx";
        LocalDate holiday = LocalDate.parse("2026-01-06");
        return new MarketTradingCalendarSnapshot(
            exchange,
            MarketSegment.EQUITY_CASH,
            LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),
            java.util.EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            List.of(new MarketTradingCalendarSnapshot.SessionWindow(
                LocalTime.of(9, 15),
                LocalTime.of(15, 30)
            )),
            List.of(new MarketTradingCalendarSnapshot.HolidayDeclaration(
                holiday,
                exchange,
                MarketSegment.EQUITY_CASH,
                sourceUrl,
                LocalDate.parse("2026-01-01")
            )),
            List.of(),
            sourceUrl,
            LocalDate.parse("2026-01-01")
        );
    }

    private CronTask quoteTask(Harness harness) {
        return harness.tasks().stream()
            .filter(task -> task.getExpression().equals(QUOTE_CRON))
            .findFirst()
            .orElseThrow();
    }

    private record Harness(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        PriorityStage3EnrichmentService priorityStage3,
        java.util.List<CronTask> tasks,
        InMemoryJobExecutionRepository repository
    ) { }
}
