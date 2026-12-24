package com.investiq.scheduling.config;

import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.RetryableMarketDataException;
import com.investiq.scheduling.model.JobStatusResponse;
import com.investiq.scheduling.service.JobExecutionCoordinator;
import com.investiq.scheduling.service.RetryableJobException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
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
        "technical-features",
        "jev-decisions",
        "equity-summary-publication",
        "market-data-cache-sync",
        "market-data-refresh"
    );

    private final JobExecutionCoordinator coordinator;
    private final MarketDataPipelineService pipeline;
    private final EquitySummaryPublicationService publication;
    private final Clock clock;

    public MarketDataPipelineScheduler(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        Clock clock
    ) {
        this.coordinator = coordinator;
        this.pipeline = pipeline;
        this.publication = publication;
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
        }
    }

    private void execute(JobStatusResponse job) {
        String idempotencyKey = idempotencyKey(job);
        coordinator.execute(
            job.jobKey(),
            idempotencyKey,
            () -> {
                if (job.jobKey().equals("equity-summary-publication")) {
                    publication.publish();
                } else {
                    executePipeline(job.jobKey());
                }
            }
        );
    }

    private void executePipeline(String jobKey) {
        try {
            pipeline.execute(jobKey);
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
        return DateTimeFormatter.ISO_LOCAL_DATE
            .withZone(ZoneId.of(job.timezone()))
            .format(now);
    }
}
