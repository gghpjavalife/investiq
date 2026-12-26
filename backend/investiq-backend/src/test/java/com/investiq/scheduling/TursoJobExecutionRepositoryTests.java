package com.investiq.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import com.investiq.scheduling.service.TursoJobExecutionRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TursoJobExecutionRepositoryTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void leaseIsAcquiredOnlyWhenNoUnexpiredOwnerExists() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode returned = mapper.createObjectNode().put("lease_key", "quotes");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(returned));
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);

        assertThat(repository.tryAcquire("quotes", "owner-1")).isTrue();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("ON CONFLICT(lease_key) DO UPDATE")
            .contains("expires_at <= ?")
            .contains("RETURNING lease_key");
        assertThat(args.getValue()).hasSize(5);
        assertThat(args.getValue().get(0)).isEqualTo("quotes");
        assertThat(args.getValue().get(1)).isEqualTo("owner-1");
    }

    @Test
    void readsAllRunningExecutionsForCoordinationChecks() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode returned = mapper.createObjectNode()
            .put("execution_id", "exec-1")
            .put("job_key", "market-quotes-sync")
            .put("idempotency_key", "bucket-1")
            .put("status", "RUNNING")
            .put("started_at", "2026-12-25T10:00:00Z")
            .put("attempt", 1)
            .put("max_attempts", 3);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(returned));
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);

        List<JobExecution> running = repository.findRunningExecutions("market-quotes-sync");

        assertThat(running).singleElement()
            .extracting(JobExecution::executionId)
            .isEqualTo("exec-1");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("status = 'RUNNING'")
            .contains("ORDER BY started_at DESC");
        assertThat(args.getValue()).containsExactly("market-quotes-sync");
    }

    @Test
    void readsOnlyRequestedUnexpiredDurableLeases() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode returned = mapper.createObjectNode().put("lease_key", "market-quotes-sync");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(returned));
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);

        List<String> active = repository.findActiveLeaseKeys(
            List.of("market-quotes-sync", "equity-summary-publication"),
            Instant.parse("2026-12-25T10:00:00Z")
        );

        assertThat(active).containsExactly("market-quotes-sync");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("FROM investiq_job_leases")
            .contains("lease_key IN (?, ?)")
            .contains("expires_at > ?")
            .contains("ORDER BY lease_key")
            .doesNotContain("DELETE", "UPDATE", "INSERT");
        assertThat(args.getValue()).containsExactly(
            "equity-summary-publication",
            "market-quotes-sync",
            "2026-12-25T10:00:00.000000000Z"
        );
    }

    @Test
    void executionAuditStoresAttemptMetadataWithoutCredentials() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        ObjectNode returned = mapper.createObjectNode().put("execution_id", "exec-1");
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(returned));
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);
        JobExecution execution = new JobExecution(
            "exec-1",
            "market-quotes-sync",
            "202612240930",
            JobExecutionState.RUNNING,
            2,
            3,
            Instant.parse("2026-12-24T03:30:00Z"),
            null,
            null
        );

        repository.save(execution);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("investiq_job_executions")
            .contains("json_object('attempt', ?, 'maxAttempts', ?)")
            .contains("investiq_job_executions.status = 'RUNNING'")
            .contains("RETURNING execution_id");
        assertThat(args.getValue()).contains(2, 3);
        assertThat(args.getValue()).doesNotContain("secret", "token");
    }

    @Test
    void expiredRunningExecutionsAreRecoveredWithoutDeletingHistory() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);

        repository.recoverExpiredRunningExecutions(
            Instant.parse("2026-12-25T10:00:00Z")
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("WHERE status = 'RUNNING'")
            .contains("NOT EXISTS")
            .contains("l.owner = investiq_job_executions.execution_id")
            .contains("l.expires_at > ?")
            .contains("l.owner <> investiq_job_executions.execution_id")
            .contains("'lease-superseded'")
            .contains("INTERRUPTED_LEASE_EXPIRED");
        assertThat(sql.getValue()).doesNotContain("DELETE");
    }

    @Test
    void scopedRecoveryTargetsOneJobAndIsIdempotentByRunningStateGuard() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);
        Instant now = Instant.parse("2026-12-25T10:00:00Z");

        repository.recoverExpiredRunningExecutions("market-quotes-sync", now);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("WHERE status = 'RUNNING' AND job_key = ?")
            .contains("AND NOT EXISTS");
        assertThat(args.getValue()).hasSize(4)
            .contains("market-quotes-sync");
    }

    @Test
    void successfulLateSaveCannotOverwriteRecoveredFailure() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode().add(mapper.createObjectNode()
                .put("execution_id", "exec-1")));
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);
        JobExecution execution = new JobExecution(
            "exec-1",
            "market-quotes-sync",
            "batch-1",
            JobExecutionState.SUCCEEDED,
            1,
            3,
            Instant.parse("2026-12-25T09:00:00Z"),
            Instant.parse("2026-12-25T10:00:00Z"),
            null
        );

        repository.save(execution);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue())
            .contains("WHERE investiq_job_executions.execution_id = excluded.execution_id")
            .contains("AND investiq_job_executions.status = 'RUNNING'");
    }

    @Test
    void expiredLeaseOwnerCannotRenewItsLease() {
        HttpTursoResearchRepository turso = mock(HttpTursoResearchRepository.class);
        when(turso.executeScheduledJobStatement(anyString(), anyList()))
            .thenReturn(mapper.createArrayNode());
        TursoJobExecutionRepository repository = new TursoJobExecutionRepository(turso);

        repository.renew(
            "market-quotes-sync",
            "old-owner",
            Instant.parse("2026-12-25T11:00:00Z")
        );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Object>> args = ArgumentCaptor.forClass(List.class);
        verify(turso).executeScheduledJobStatement(sql.capture(), args.capture());
        assertThat(sql.getValue()).contains("owner = ? AND expires_at > ?");
        assertThat(args.getValue()).hasSize(5);
    }
}
