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
            .contains("INTERRUPTED_LEASE_EXPIRED");
        assertThat(sql.getValue()).doesNotContain("DELETE");
    }
}
