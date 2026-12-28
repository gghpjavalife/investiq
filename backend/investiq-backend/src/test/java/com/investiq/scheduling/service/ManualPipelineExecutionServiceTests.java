package com.investiq.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investiq.marketdata.service.EquitySummaryPublicationService;
import com.investiq.marketdata.service.MarketDataPipelineService;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.ManualHistoryBackfillRequest;
import com.investiq.scheduling.model.ManualPipelineExecutionRequest;
import com.investiq.scheduling.model.ScheduledJobDefinition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.mockito.InOrder;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

class ManualPipelineExecutionServiceTests {
    private static final String OPERATOR_TOKEN =
        "synthetic-operator-token-for-unit-tests-only";
    private static final String RUN_ID = "c7897812-f69f-4d05-bd01-aa619ed6d5f7";
    private static final List<String> FULL_PIPELINE = List.of(
        "instrument-catalog-sync",
        "equity-fundamentals-sync",
        "equity-history-sync",
        "market-quotes-sync",
        "equity-summary-publication"
    );

    @Test
    void runsStagesInOrderThroughCoordinatorWithoutEnablingScheduling() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        JobExecutionCoordinator coordinator = coordinator(repository, true);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator, pipeline, publication, repository, false
        );

        var result = service.execute(
            new ManualPipelineExecutionRequest(RUN_ID, FULL_PIPELINE),
            OPERATOR_TOKEN
        );

        assertThat(coordinator.status().enabled()).isFalse();
        assertThat(coordinator.status().jobs()).allSatisfy(
            job -> assertThat(job.enabled()).isFalse()
        );
        assertThat(result.schedulingEnabled()).isFalse();
        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactlyElementsOf(FULL_PIPELINE);
        assertThat(result.jobs()).allSatisfy(
            job -> assertThat(job.status()).isEqualTo(JobExecutionState.SUCCEEDED.name())
        );
        InOrder executionOrder = inOrder(pipeline, publication);
        executionOrder.verify(pipeline).executeScheduled("instrument-catalog-sync");
        executionOrder.verify(pipeline).executeScheduled("equity-fundamentals-sync");
        executionOrder.verify(pipeline).executeScheduled("equity-history-sync");
        executionOrder.verify(pipeline).executeScheduled("market-quotes-sync");
        executionOrder.verify(publication).publish();
        verify(pipeline, never()).checkpointStatusForJob(
            org.mockito.ArgumentMatchers.anyString()
        );
        assertThat(repository.findActiveLeaseKeys(
            List.of(JobExecutionCoordinator.SCHEDULED_PIPELINE_LEASE_KEY),
            Instant.parse("2026-01-06T12:00:00Z")
        )).isEmpty();
    }

    @Test
    void runsStandaloneQuoteRefreshWithoutRunningOtherStagesOrPublication() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );

        var result = service.execute(
            new ManualPipelineExecutionRequest(RUN_ID, List.of("market-quotes-sync")),
            OPERATOR_TOKEN
        );

        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactly("market-quotes-sync");
        verify(pipeline).executeScheduled("market-quotes-sync");
        verify(pipeline, never()).executeScheduled("instrument-catalog-sync");
        verify(pipeline, never()).executeScheduled("equity-fundamentals-sync");
        verify(pipeline, never()).executeScheduled("equity-history-sync");
        verify(publication, never()).publish();
    }

    @Test
    void runsStandalonePublicationWithoutRunningOtherPipelineStages() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );

        var result = service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("equity-summary-publication")
            ),
            OPERATOR_TOKEN
        );

        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactly("equity-summary-publication");
        verify(publication).publish();
        verify(pipeline, never()).executeScheduled(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void passesExplicitThirtyKeySelectionOnlyToTheStandaloneQuoteJob() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );
        List<String> keys = targetedQuoteKeys(30);

        var result = service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("market-quotes-sync"),
                keys
            ),
            OPERATOR_TOKEN
        );

        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactly("market-quotes-sync");
        verify(pipeline).executeScheduled("market-quotes-sync", keys);
        verify(pipeline, never()).executeScheduled("market-quotes-sync");
        verify(pipeline, never()).executeScheduled("instrument-catalog-sync");
        verify(publication, never()).publish();
    }

    @Test
    void rejectsInvalidTargetedSelectionsBeforeCoordinatingAnyJob() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );
        List<String> keys = targetedQuoteKeys(30);
        List<ManualPipelineExecutionRequest> invalidRequests = List.of(
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), List.of()
            ),
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), List.of(keys.get(0), keys.get(0))
            ),
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), List.of("not-a-canonical-key")
            ),
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("instrument-catalog-sync"), keys
            ),
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), targetedQuoteKeys(31)
            )
        );

        for (ManualPipelineExecutionRequest request : invalidRequests) {
            assertThatThrownBy(() -> service.execute(request, OPERATOR_TOKEN))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        }

        verify(pipeline, never()).executeScheduled(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyList()
        );
    }

    @Test
    void targetedSelectionIsPartOfManualRunIdempotency() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );
        List<String> firstSelection = targetedQuoteKeys(2);
        List<String> secondSelection = List.of(
            firstSelection.get(0),
            "NSE_EQ|INE999999999"
        );

        service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), firstSelection
            ),
            OPERATOR_TOKEN
        );
        service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID, List.of("market-quotes-sync"), secondSelection
            ),
            OPERATOR_TOKEN
        );

        verify(pipeline).executeScheduled("market-quotes-sync", firstSelection);
        verify(pipeline).executeScheduled(
            "market-quotes-sync",
            secondSelection.stream().sorted().toList()
        );
    }

    @Test
    void runsStandaloneHistorySyncWithoutRunningOtherStagesOrPublication() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        JobExecutionCoordinator coordinator = coordinator(repository, true);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator, pipeline, publication, repository, false
        );

        var result = service.execute(
            new ManualPipelineExecutionRequest(RUN_ID, List.of("equity-history-sync")),
            OPERATOR_TOKEN
        );

        assertThat(coordinator.status().enabled()).isFalse();
        assertThat(result.schedulingEnabled()).isFalse();
        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactly("equity-history-sync");
        verify(pipeline).executeScheduled("equity-history-sync");
        verify(pipeline, never()).executeScheduled("instrument-catalog-sync");
        verify(pipeline, never()).executeScheduled("equity-fundamentals-sync");
        verify(pipeline, never()).executeScheduled("market-quotes-sync");
        verify(publication, never()).publish();
    }

    @Test
    void runsStandaloneCanonicalHistoryAttestationWithoutRunningProviderJobs() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );

        var result = service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("equity-history-attestation")
            ),
            OPERATOR_TOKEN
        );

        assertThat(result.jobs()).extracting(job -> job.jobKey())
            .containsExactly("equity-history-attestation");
        verify(pipeline).attestCanonicalHistory();
        verify(pipeline, never()).executeScheduled("equity-history-sync");
        verify(pipeline, never()).executeScheduled("instrument-catalog-sync");
        verify(publication, never()).publish();
    }

    @Test
    void rejectsUnauthorizedRequestsBeforeExecutingAnyStage() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );

        assertThatThrownBy(() -> service.execute(
            new ManualPipelineExecutionRequest(RUN_ID, FULL_PIPELINE),
            "incorrect-token"
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);

        assertThatThrownBy(() -> service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("equity-history-sync")
            ),
            "incorrect-token"
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);

        verify(pipeline, never()).executeScheduled(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void historyBackfillRequiresOperatorAuthenticationAndExplicitConfirmation() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );
        ManualHistoryBackfillRequest unconfirmed = backfillRequest(false);

        assertThatThrownBy(() -> service.executeHistoryBackfill(
            unconfirmed,
            "incorrect-token"
        )).isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        assertThatThrownBy(() -> service.executeHistoryBackfill(
            unconfirmed,
            OPERATOR_TOKEN
        )).isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(pipeline, never()).dryRunHistoryBackfill(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyList()
        );
        verify(pipeline, never()).executeHistoryBackfill(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyList()
        );
    }

    @Test
    void confirmedHistoryBackfillUsesDurableCoordinatorAndRejectsDuplicateRunId() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        JobExecutionCoordinator coordinator = coordinator(repository, true);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator,
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );
        var dryRun = new MarketDataPipelineService.HistoryBackfillDryRun(
            java.time.LocalDate.parse("2025-12-03"),
            java.time.LocalDate.parse("2025-12-08"),
            1,
            1,
            1,
            100,
            1,
            400,
            1,
            "checkpoint-id",
            "NOT_STARTED",
            ""
        );
        var execution = new MarketDataPipelineService.HistoryBackfillExecution(
            false,
            1,
            1,
            0,
            1,
            1,
            0,
            "checkpoint-id",
            "NSE_EQ|INE000000001"
        );
        when(pipeline.dryRunHistoryBackfill(
            dryRun.fromDate(),
            dryRun.toDate(),
            List.of("NSE_EQ|INE000000001")
        )).thenReturn(dryRun);
        when(pipeline.executeHistoryBackfill(
            dryRun.fromDate(),
            dryRun.toDate(),
            List.of("NSE_EQ|INE000000001")
        )).thenReturn(execution);
        ManualHistoryBackfillRequest confirmed = backfillRequest(true);

        var result = service.executeHistoryBackfill(confirmed, OPERATOR_TOKEN);

        assertThat(result.executionStatus()).isEqualTo(JobExecutionState.SUCCEEDED.name());
        assertThat(result.complete()).isFalse();
        assertThat(result.remainingProviderRequests()).isZero();
        assertThat(coordinator.status().enabled()).isFalse();
        assertThatThrownBy(() -> service.executeHistoryBackfill(
            confirmed,
            OPERATOR_TOKEN
        )).isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.CONFLICT);
        verify(pipeline).executeHistoryBackfill(
            dryRun.fromDate(),
            dryRun.toDate(),
            List.of("NSE_EQ|INE000000001")
        );
    }

    @Test
    void historyBackfillRejectsAnActiveConflictingHistoryLease() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        JobExecutionCoordinator coordinator = coordinator(repository, true);
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator,
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );
        when(pipeline.dryRunHistoryBackfill(
            java.time.LocalDate.parse("2025-12-03"),
            java.time.LocalDate.parse("2025-12-08"),
            List.of("NSE_EQ|INE000000001")
        )).thenReturn(new MarketDataPipelineService.HistoryBackfillDryRun(
            java.time.LocalDate.parse("2025-12-03"),
            java.time.LocalDate.parse("2025-12-08"),
            1, 1, 1, 100, 1, 400, 1,
            "checkpoint-id", "NOT_STARTED", ""
        ));

        try (DurableJobLease ignored = DurableJobLease.tryAcquire(
            repository,
            Clock.fixed(Instant.parse("2026-01-06T12:00:00Z"), ZoneOffset.UTC),
            "equity-history-sync",
            "existing-history-run",
            Duration.ofHours(1),
            Duration.ofMinutes(15),
            Thread.currentThread()
        ).orElseThrow()) {
            assertThatThrownBy(() -> service.executeHistoryBackfill(
                backfillRequest(true),
                OPERATOR_TOKEN
            )).isInstanceOf(ResponseStatusException.class)
                .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        }
        verify(pipeline, never()).executeHistoryBackfill(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyList()
        );
    }

    @Test
    void duplicateRunIdReturnsStoredExecutionsWithoutRepeatingPipelineWork() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );
        var request = new ManualPipelineExecutionRequest(
            RUN_ID,
            List.of("instrument-catalog-sync")
        );

        var first = service.execute(request, OPERATOR_TOKEN);
        var duplicate = service.execute(request, OPERATOR_TOKEN);

        assertThat(duplicate.jobs().get(0).executionId())
            .isEqualTo(first.jobs().get(0).executionId());
        verify(pipeline).executeScheduled("instrument-catalog-sync");
    }

    @Test
    void rejectsOutOfOrderStagesBeforeExecution() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );

        assertThatThrownBy(() -> service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("instrument-catalog-sync", "equity-history-sync")
            ),
            OPERATOR_TOKEN
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(pipeline, never()).executeScheduled(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void rejectsStandaloneHistoryCombinedWithOtherStagesBeforeExecution() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        ManualPipelineExecutionService service = service(
            coordinator(repository, true),
            pipeline,
            mock(EquitySummaryPublicationService.class),
            repository,
            false
        );

        assertThatThrownBy(() -> service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                List.of("equity-history-sync", "market-quotes-sync")
            ),
            OPERATOR_TOKEN
        ))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(pipeline, never()).executeScheduled(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void dependencyFailureStopsBeforePublicationAndLaterStages() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MarketDataPipelineService pipeline = mock(MarketDataPipelineService.class);
        EquitySummaryPublicationService publication =
            mock(EquitySummaryPublicationService.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("synthetic dependency failure"))
            .when(pipeline).executeScheduled("equity-fundamentals-sync");
        ManualPipelineExecutionService service = service(
            coordinator(repository, true), pipeline, publication, repository, false
        );

        assertThatThrownBy(() -> service.execute(
            new ManualPipelineExecutionRequest(
                RUN_ID,
                FULL_PIPELINE.subList(0, 5)
            ),
            OPERATOR_TOKEN
        )).isInstanceOf(IllegalStateException.class)
            .hasMessage("synthetic dependency failure");

        verify(pipeline).executeScheduled("instrument-catalog-sync");
        verify(pipeline).executeScheduled("equity-fundamentals-sync");
        verify(pipeline, never()).executeScheduled("equity-history-sync");
        verify(pipeline, never()).executeScheduled("market-quotes-sync");
        verify(publication, never()).publish();
    }

    @Test
    void manualExecutionCannotBeEnabledAlongsideAutomaticScheduling() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MockEnvironment environment = new MockEnvironment()
            .withProperty("investiq.scheduling.manual.enabled", "true")
            .withProperty("investiq.scheduling.execution-store", "turso");
        environment.setActiveProfiles("local");
        JobExecutionCoordinator coordinator = new JobExecutionCoordinator(
            repository,
            Clock.fixed(Instant.parse("2026-01-06T12:00:00Z"), ZoneOffset.UTC),
            true,
            "Asia/Kolkata",
            0,
            environment
        );

        assertThatThrownBy(() -> coordinator.executeManually(
            "instrument-catalog-sync",
            "manual-blocked-when-scheduled",
            () -> { }
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Manual pipeline execution is disabled");
    }

    @Test
    void manualExecutionRequiresExplicitEnablementAndDurableLeases() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        JobExecutionCoordinator disabled = coordinator(repository, false);

        assertThatThrownBy(() -> disabled.executeManually(
            "instrument-catalog-sync",
            "manual-disabled",
            () -> { }
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Manual pipeline execution is disabled");

        assertThatThrownBy(() -> service(
            disabled,
            mock(MarketDataPipelineService.class),
            mock(EquitySummaryPublicationService.class),
            repository,
            true
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("disabled scheduling");
    }

    private ManualPipelineExecutionService service(
        JobExecutionCoordinator coordinator,
        MarketDataPipelineService pipeline,
        EquitySummaryPublicationService publication,
        JobExecutionRepository repository,
        boolean schedulerEnabled
    ) {
        return new ManualPipelineExecutionService(
            coordinator,
            pipeline,
            publication,
            repository,
            OPERATOR_TOKEN,
            schedulerEnabled,
            "turso",
            true
        );
    }

    private List<String> targetedQuoteKeys(int count) {
        return java.util.stream.IntStream.range(0, count)
            .mapToObj(index -> String.format(
                java.util.Locale.ROOT,
                "NSE_EQ|INE%09d",
                index + 1
            ))
            .toList();
    }

    private JobExecutionCoordinator coordinator(
        JobExecutionRepository repository,
        boolean manualEnabled
    ) {
        MockEnvironment environment = new MockEnvironment()
            .withProperty("investiq.scheduling.manual.enabled", Boolean.toString(manualEnabled));
        environment.setActiveProfiles("local");
        return new JobExecutionCoordinator(
            repository,
            Clock.fixed(Instant.parse("2026-01-06T12:00:00Z"), ZoneOffset.UTC),
            false,
            "Asia/Kolkata",
            0,
            environment
        );
    }

    private ManualHistoryBackfillRequest backfillRequest(boolean confirmed) {
        return new ManualHistoryBackfillRequest(
            RUN_ID,
            java.time.LocalDate.parse("2025-12-03"),
            java.time.LocalDate.parse("2025-12-08"),
            List.of("NSE_EQ|INE000000001"),
            confirmed
        );
    }

    private static final class DurableMemoryRepository
        extends InMemoryJobExecutionRepository {
        @Override
        public boolean supportsCrossProcessLeases() {
            return true;
        }
    }
}
