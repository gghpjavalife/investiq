package com.investiq.scheduling.config;

import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketExchange;
import com.investiq.marketdata.service.MarketSegment;
import com.investiq.marketdata.service.MarketTradingCalendarService;
import com.investiq.marketdata.service.MarketTradingCalendarStatus;
import com.investiq.marketdata.service.PriorityStage3EnrichmentService;
import com.investiq.marketdata.service.RetryableMarketDataException;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.JobExecutionCoordinator.ExecutionGate;
import com.investiq.scheduling.service.RetryableJobException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;

@Configuration
@ConditionalOnProperty(
    name = "investiq.scheduling.enabled",
    havingValue = "true"
)
public class MarketDataPipelineScheduler implements SchedulingConfigurer {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(MarketDataPipelineScheduler.class);
    private static final Set<String> DATA_JOB_KEYS = Set.of(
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
    private static final Map<String, List<String>> JOB_DEPENDENCIES = Map.of(
        "equity-fundamentals-sync", List.of("instrument-catalog-sync"),
        "equity-history-sync", List.of(
            "instrument-catalog-sync",
            "equity-fundamentals-sync"
        ),
        "market-quotes-sync", List.of(
            "instrument-catalog-sync",
            "equity-fundamentals-sync",
            "equity-history-sync"
        ),
        "upstox-options-enrichment-sync", List.of("instrument-catalog-sync"),
        "yahoo-research-enrichment-sync", List.of("instrument-catalog-sync"),
        "equity-summary-publication", List.of(
            "instrument-catalog-sync",
            "equity-fundamentals-sync",
            "equity-history-sync",
            "market-quotes-sync"
        )
    );

    private final JobExecutionCoordinator coordinator;
    private final MarketDataPipelineService pipeline;
    private final EquitySummaryPublicationService publication;
    private final PriorityStage3EnrichmentService priorityStage3;
    private final MarketTradingCalendarService tradingCalendar;
    private final Clock clock;

    public MarketDataPipelineScheduler(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        PriorityStage3EnrichmentService priorityStage3,
        MarketTradingCalendarService tradingCalendar,
        Clock clock
    ) {
        this.coordinator = coordinator;
        this.pipeline = pipeline;
        this.publication = publication;
        this.priorityStage3 = priorityStage3;
        this.tradingCalendar = tradingCalendar;
        this.clock = clock;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        List<JobStatusResponse> jobs = coordinator.status().jobs();
        for (JobStatusResponse job : jobs) {
            if (!DATA_JOB_KEYS.contains(job.jobKey()) || !job.enabled()) {
                continue;
            }
            boolean supported = job.jobKey().equals("equity-summary-publication")
                || job.jobKey().equals("equity-priority-stage3-enrichment")
                || pipeline.supports(job.jobKey());
            if (!supported) {
                LOGGER.warn(
                    "Scheduled job {} is enabled but has no configured provider adapter; "
                        + "no trigger was registered.",
                    job.jobKey()
                );
                continue;
            }
            if (!CronExpression.isValidExpression(job.scheduleDescription())) {
                throw new IllegalStateException(
                    "Invalid cron expression configured for " + job.jobKey() + "."
                );
            }
            registrar.addCronTask(new CronTask(
                () -> execute(job),
                new CronTrigger(job.scheduleDescription(), ZoneId.of(job.timezone()))
            ));
            if (job.jobKey().equals("market-quotes-sync")) {
                registrar.addTriggerTask(
                    () -> execute(job),
                    new MarketSpecialSessionTrigger(
                        tradingCalendar,
                        clock,
                        MarketSegment.EQUITY_CASH,
                        Duration.ofMinutes(3)
                    )
                );
            } else if (job.jobKey().equals("equity-priority-stage3-enrichment")) {
                registrar.addTriggerTask(
                    () -> execute(job),
                    new MarketSpecialSessionTrigger(
                        tradingCalendar,
                        clock,
                        MarketSegment.EQUITY_CASH,
                        Duration.ofMinutes(15)
                    )
                );
            }
        }
    }

    private void execute(JobStatusResponse job) {
        String idempotencyKey = idempotencyKey(job);
        JobExecution execution = coordinator.executeScheduled(
            job.jobKey(),
            idempotencyKey,
            conflictLeaseKeys(job.jobKey()),
            () -> executionGate(job.jobKey()),
            () -> {
                if (job.jobKey().equals("equity-summary-publication")) {
                    publication.publish();
                } else if (job.jobKey().equals("equity-priority-stage3-enrichment")) {
                    executePriorityStage3(idempotencyKey);
                } else {
                    executePipeline(job.jobKey());
                }
            }
        );
        if (job.jobKey().equals("market-quotes-sync")
            && execution.state() == JobExecutionState.SUCCEEDED) {
            coordinator.executeScheduled(
                "equity-summary-publication",
                "quote-" + idempotencyKey,
                conflictLeaseKeys("equity-summary-publication"),
                () -> executionGate("equity-summary-publication"),
                publication::publish
            );
        }
    }

    private ExecutionGate executionGate(String jobKey) {
        if (isTradingSessionDependent(jobKey)) {
            Instant now = clock.instant();
            List<MarketTradingCalendarStatus> marketStatuses =
                java.util.Arrays.stream(MarketExchange.values())
                    .map(exchange -> tradingCalendar.status(
                        exchange,
                        MarketSegment.EQUITY_CASH,
                        now
                    ))
                    .toList();
            List<MarketExchange> unknownMarkets = marketStatuses.stream()
                .filter(status ->
                    status.state() == MarketTradingCalendarStatus.State.UNKNOWN
                )
                .map(MarketTradingCalendarStatus::exchange)
                .toList();
            if (!unknownMarkets.isEmpty()) {
                return new ExecutionGate(
                    JobExecutionState.SKIPPED_CALENDAR_UNKNOWN,
                    "TRADING_CALENDAR_UNKNOWN:" + String.join(
                        ",",
                        unknownMarkets.stream().map(Enum::name).toList()
                    )
                );
            }
            boolean allMarketsClosed = marketStatuses.stream()
                .allMatch(status ->
                    status.state() == MarketTradingCalendarStatus.State.CLOSED
                );
            if (allMarketsClosed) {
                return new ExecutionGate(
                    JobExecutionState.SKIPPED_MARKET_CLOSED,
                    "MARKET_CLOSED"
                );
            }
        }

        for (String upstreamJob : JOB_DEPENDENCIES.getOrDefault(jobKey, List.of())) {
            String checkpointStatus = pipeline.checkpointStatusForJob(upstreamJob);
            if (!"SUCCEEDED".equals(checkpointStatus)) {
                return new ExecutionGate(
                    JobExecutionState.SKIPPED_DEPENDENCY,
                    "UPSTREAM_CHECKPOINT_NOT_SUCCEEDED:"
                        + upstreamJob + ":" + checkpointStatus
                );
            }
        }
        return null;
    }

    private boolean isTradingSessionDependent(String jobKey) {
        return jobKey.equals("market-quotes-sync")
            || jobKey.equals("equity-priority-stage3-enrichment");
    }

    private List<String> conflictLeaseKeys(String jobKey) {
        if (jobKey.equals("macro-context-sync")) {
            return List.of(JobExecutionCoordinator.SCHEDULED_MACRO_LEASE_KEY);
        }
        if (jobKey.equals("equity-summary-publication")
            || jobKey.equals("equity-priority-stage3-enrichment")) {
            return List.of(
                JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY,
                JobExecutionCoordinator.SCHEDULED_MACRO_LEASE_KEY
            );
        }
        return List.of(JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY);
    }

    private void executePriorityStage3(String idempotencyKey) {
        try {
            priorityStage3.run(idempotencyKey);
        } catch (RuntimeException failure) {
            RetryableMarketDataException retryable = retryableCause(failure);
            if (retryable == null) {
                throw failure;
            }
            throw new RetryableJobException(
                "Another Stage 3 run is active; priority enrichment can be retried.",
                failure,
                retryable.retryAfter()
            );
        }
    }

    private void executePipeline(String jobKey) {
        try {
            pipeline.executeScheduled(jobKey);
        } catch (RuntimeException failure) {
            RetryableMarketDataException retryable = retryableCause(failure);
            if (retryable == null) {
                throw failure;
            }
            throw new RetryableJobException(
                "A market-data provider request can be retried for " + jobKey + ".",
                failure,
                retryable.retryAfter()
            );
        }
    }

    private RetryableMarketDataException retryableCause(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof RetryableMarketDataException retryable) {
                return retryable;
            }
            current = current.getCause();
        }
        return null;
    }

    private String idempotencyKey(JobStatusResponse job) {
        Instant now = clock.instant();
        if (job.jobKey().equals("market-quotes-sync")) {
            long bucket = Math.floorDiv(now.getEpochSecond(), 180) * 180;
            return Long.toString(bucket);
        }
        if (job.jobKey().equals("equity-priority-stage3-enrichment")) {
            long bucket = Math.floorDiv(now.getEpochSecond(), 900) * 900;
            return "priority-" + bucket;
        }
        return DateTimeFormatter.ISO_LOCAL_DATE
            .withZone(ZoneId.of(job.timezone()))
            .format(now);
    }
}
