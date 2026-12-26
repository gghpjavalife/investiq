package com.investiq.scheduling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.marketdata.persistence.EquityPublicationStore;
import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler;
import com.investiq.marketdata.service.LegacyInstrumentHistoryReconciler.HistoryPreflight;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.model.LegacyHistoryReconciliationConfirmationRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

class ManualLegacyHistoryReconciliationServiceTests {
    private static final String OPERATOR_TOKEN =
        "synthetic-operator-token-for-unit-tests-only";
    private static final String RUN_ID = "c7897812-f69f-4d05-bd01-aa619ed6d5f7";
    private static final String UNIVERSE_KEY = "NSE_BSE_EQUITIES";
    private static final Clock CLOCK = Clock.fixed(
        Instant.parse("2026-12-25T07:00:00Z"),
        ZoneOffset.UTC
    );
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void requiresOperatorAuthenticationBeforeReadOnlyPreflight() {
        Fixture fixture = fixture();

        assertStatus(
            () -> fixture.service().preflight(RUN_ID, "wrong-token"),
            HttpStatus.FORBIDDEN
        );

        verify(fixture.reconciler(), never()).preflight();
        assertThat(fixture.repository().leaseAcquireCalls).isZero();
    }

    @Test
    void refusesConstructionOutsideLocalModeOrWithSchedulingEnabled() {
        Fixture fixture = fixture();

        assertThatThrownBy(() -> service(
            fixture.coordinator(),
            fixture.reconciler(),
            fixture.repository(),
            fixture.publicationStore(),
            true,
            true,
            true
        )).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service(
            fixture.coordinator(),
            fixture.reconciler(),
            fixture.repository(),
            fixture.publicationStore(),
            false,
            true,
            false
        )).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service(
            fixture.coordinator(),
            fixture.reconciler(),
            fixture.repository(),
            fixture.publicationStore(),
            false,
            false,
            true
        )).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void preflightReportsReadOnlySnapshotAndDoesNotAcquireLeasesOrWriteExecutions() {
        Fixture fixture = fixture();

        var result = fixture.service().preflight(RUN_ID, OPERATOR_TOKEN);

        assertThat(result.canExecute()).isTrue();
        assertThat(result.verifiedCanonicalMappingCount()).isEqualTo(2);
        assertThat(result.legacyOnlyCandleCount()).isEqualTo(4);
        assertThat(result.additionalCandleCount()).isEqualTo(3);
        assertThat(result.existingReconciliationOwnedRecordCount()).isEqualTo(1);
        assertThat(result.activePublication().publicationId()).isEqualTo("ready-publication-1");
        assertThat(result.confirmationCode()).isNotBlank();
        assertThat(fixture.repository().leaseAcquireCalls).isZero();
        assertThat(fixture.repository().saveCalls).isZero();
        assertThat(fixture.repository().leaseReleaseCalls).isZero();
    }

    @Test
    void refusesConfirmationWithoutSeparatePreflightAndCode() {
        Fixture fixture = fixture();

        assertStatus(
            () -> fixture.service().confirm(
                new LegacyHistoryReconciliationConfirmationRequest(RUN_ID, "guess"),
                OPERATOR_TOKEN
            ),
            HttpStatus.CONFLICT
        );

        verify(fixture.reconciler(), never()).reconcile();
    }

    @Test
    void preflightBlocksAnActiveDurableLease() {
        Fixture fixture = fixture();
        assertThat(fixture.repository().tryAcquire(
            "market-quotes-sync",
            "existing-quote-owner"
        )).isTrue();

        var result = fixture.service().preflight(RUN_ID, OPERATOR_TOKEN);

        assertThat(result.canExecute()).isFalse();
        assertThat(result.activeLeaseConflicts()).contains("market-quotes-sync");
        assertThat(result.confirmationCode()).isNull();
    }

    @Test
    void durableRunIdLeaseRejectsConcurrentConfirmation() {
        Fixture fixture = fixture();
        var preflight = fixture.service().preflight(RUN_ID, OPERATOR_TOKEN);
        String runLeaseKey = "manual-history-reconciliation-run:" + RUN_ID;
        assertThat(fixture.repository().tryAcquire(runLeaseKey, "another-confirmation"))
            .isTrue();

        assertStatus(
            () -> fixture.service().confirm(
                new LegacyHistoryReconciliationConfirmationRequest(
                    RUN_ID,
                    preflight.confirmationCode()
                ),
                OPERATOR_TOKEN
            ),
            HttpStatus.CONFLICT
        );

        verify(fixture.reconciler(), never()).reconcile();
        fixture.repository().release(runLeaseKey, "another-confirmation");
    }

    @Test
    void rechecksExecutionsAndRejectsNewConflictBeforeReconciliation() {
        Fixture fixture = fixture();
        var preflight = fixture.service().preflight(RUN_ID, OPERATOR_TOKEN);
        fixture.repository().save(new JobExecution(
            "running-quote-execution",
            "market-quotes-sync",
            "quote-run",
            JobExecutionState.RUNNING,
            1,
            3,
            CLOCK.instant(),
            null,
            null
        ));

        assertStatus(
            () -> fixture.service().confirm(
                new LegacyHistoryReconciliationConfirmationRequest(
                    RUN_ID,
                    preflight.confirmationCode()
                ),
                OPERATOR_TOKEN
            ),
            HttpStatus.CONFLICT
        );

        verify(fixture.reconciler(), never()).reconcile();
    }

    @Test
    void rejectsDuplicateRunIdsAndOnlyInvokesReconcilerAfterConfirmation() {
        Fixture fixture = fixture();
        var preflight = fixture.service().preflight(RUN_ID, OPERATOR_TOKEN);

        assertStatus(
            () -> fixture.service().preflight(RUN_ID, OPERATOR_TOKEN),
            HttpStatus.CONFLICT
        );
        assertThat(fixture.service().confirm(
            new LegacyHistoryReconciliationConfirmationRequest(
                RUN_ID,
                preflight.confirmationCode()
            ),
            OPERATOR_TOKEN
        ).status()).isEqualTo(JobExecutionState.SUCCEEDED.name());

        verify(fixture.reconciler()).reconcile();
        assertStatus(
            () -> fixture.service().preflight(RUN_ID, OPERATOR_TOKEN),
            HttpStatus.CONFLICT
        );
    }

    private Fixture fixture() {
        DurableMemoryRepository repository = new DurableMemoryRepository();
        MockEnvironment environment = new MockEnvironment()
            .withProperty("investiq.scheduling.manual.enabled", "true");
        environment.setActiveProfiles("local");
        JobExecutionCoordinator coordinator = new JobExecutionCoordinator(
            repository,
            CLOCK,
            false,
            "Asia/Kolkata",
            0,
            environment
        );
        LegacyInstrumentHistoryReconciler reconciler =
            mock(LegacyInstrumentHistoryReconciler.class);
        when(reconciler.preflight()).thenReturn(new HistoryPreflight(
            2,
            1,
            4,
            3,
            1,
            2,
            List.of(),
            "synthetic-input-fingerprint"
        ));
        when(reconciler.reconcile()).thenReturn(
            new LegacyInstrumentHistoryReconciler.ReconciliationResult(2, 1, 3, 1, 1)
        );
        EquityPublicationStore publicationStore = mock(EquityPublicationStore.class);
        ObjectNode publication = mapper.createObjectNode()
            .put("universe_key", UNIVERSE_KEY)
            .put("publication_id", "ready-publication-1")
            .put("status", "READY")
            .put("published_at", "2026-12-24T11:00:00Z")
            .put("total_symbols", 2827)
            .put("content_hash", "ready-publication-hash");
        when(publicationStore.loadActivePublication(UNIVERSE_KEY)).thenReturn(publication);
        ManualLegacyHistoryReconciliationService service = service(
            coordinator,
            reconciler,
            repository,
            publicationStore,
            false,
            true,
            true
        );
        return new Fixture(
            service,
            coordinator,
            reconciler,
            repository,
            publicationStore
        );
    }

    private ManualLegacyHistoryReconciliationService service(
        JobExecutionCoordinator coordinator,
        LegacyInstrumentHistoryReconciler reconciler,
        JobExecutionRepository repository,
        EquityPublicationStore publicationStore,
        boolean schedulerEnabled,
        boolean manualEnabled,
        boolean localProfile
    ) {
        return new ManualLegacyHistoryReconciliationService(
            coordinator,
            reconciler,
            repository,
            publicationStore,
            new ManualPipelineExecutionService(
                coordinator,
                mock(com.investiq.marketdata.service.MarketDataPipelineService.class),
                mock(com.investiq.marketdata.service.EquitySummaryPublicationService.class),
                repository,
                OPERATOR_TOKEN,
                false,
                "turso",
                true
            ),
            CLOCK,
            schedulerEnabled,
            manualEnabled,
            "turso",
            UNIVERSE_KEY,
            localProfile
        );
    }

    private void assertStatus(ThrowingCallable action, HttpStatus expectedStatus) {
        assertThatThrownBy(action)
            .isInstanceOf(ResponseStatusException.class)
            .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
            .isEqualTo(expectedStatus);
    }

    private record Fixture(
        ManualLegacyHistoryReconciliationService service,
        JobExecutionCoordinator coordinator,
        LegacyInstrumentHistoryReconciler reconciler,
        DurableMemoryRepository repository,
        EquityPublicationStore publicationStore
    ) { }

    private static final class DurableMemoryRepository
        extends InMemoryJobExecutionRepository {
        private int leaseAcquireCalls;
        private int saveCalls;
        private int leaseReleaseCalls;

        @Override
        public boolean supportsCrossProcessLeases() {
            return true;
        }

        @Override
        public boolean tryAcquire(String jobKey, String executionId) {
            leaseAcquireCalls++;
            return super.tryAcquire(jobKey, executionId);
        }

        @Override
        public List<String> findActiveLeaseKeys(List<String> leaseKeys, Instant now) {
            return super.findActiveLeaseKeys(leaseKeys, now);
        }

        @Override
        public void save(JobExecution execution) {
            saveCalls++;
            super.save(execution);
        }

        @Override
        public void release(String jobKey, String executionId) {
            leaseReleaseCalls++;
            super.release(jobKey, executionId);
        }
    }
}
