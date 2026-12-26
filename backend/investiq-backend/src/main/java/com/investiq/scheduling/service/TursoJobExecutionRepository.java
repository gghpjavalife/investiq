package com.investiq.scheduling.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.investiq.portfolio.repository.HttpTursoResearchRepository;
import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(
    name = "investiq.scheduling.execution-store",
    havingValue = "turso"
)
public class TursoJobExecutionRepository implements JobExecutionRepository {
    private static final DateTimeFormatter DATABASE_TIMESTAMP =
        DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'")
            .withZone(java.time.ZoneOffset.UTC);

    private final HttpTursoResearchRepository turso;

    public TursoJobExecutionRepository(HttpTursoResearchRepository turso) {
        this.turso = turso;
    }

    @Override
    public Optional<JobExecution> findByIdempotencyKey(
        String jobKey,
        String idempotencyKey
    ) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT execution_id, job_key, idempotency_key, status, "
                + "started_at, finished_at, error_code, "
                + "json_extract(metadata_json, '$.attempt') AS attempt, "
                + "json_extract(metadata_json, '$.maxAttempts') AS max_attempts "
                + "FROM investiq_job_executions "
                + "WHERE job_key = ? AND idempotency_key = ? LIMIT 1",
            List.of(jobKey, idempotencyKey)
        );
        return firstExecution(rows);
    }

    @Override
    public Optional<JobExecution> findLatest(String jobKey) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT execution_id, job_key, idempotency_key, status, "
                + "started_at, finished_at, error_code, "
                + "json_extract(metadata_json, '$.attempt') AS attempt, "
                + "json_extract(metadata_json, '$.maxAttempts') AS max_attempts "
                + "FROM investiq_job_executions "
                + "WHERE job_key = ? ORDER BY started_at DESC LIMIT 1",
            List.of(jobKey)
        );
        return firstExecution(rows);
    }

    @Override
    public List<JobExecution> findRunningExecutions(String jobKey) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT execution_id, job_key, idempotency_key, status, "
                + "started_at, finished_at, error_code, "
                + "json_extract(metadata_json, '$.attempt') AS attempt, "
                + "json_extract(metadata_json, '$.maxAttempts') AS max_attempts "
                + "FROM investiq_job_executions "
                + "WHERE job_key = ? AND status = 'RUNNING' "
                + "ORDER BY started_at DESC",
            List.of(jobKey)
        );
        List<JobExecution> executions = new ArrayList<>();
        if (rows.isArray()) {
            for (JsonNode row : rows) {
                executions.add(execution(row));
            }
        }
        return List.copyOf(executions);
    }

    @Override
    public List<String> findActiveLeaseKeys(List<String> leaseKeys, Instant now) {
        List<String> keys = leaseKeys == null
            ? List.of()
            : leaseKeys.stream().filter(key -> key != null && !key.isBlank())
                .distinct().sorted().toList();
        if (keys.isEmpty()) {
            return List.of();
        }
        if (now == null) {
            throw new IllegalArgumentException("Active lease lookup requires a timestamp.");
        }
        String placeholders = String.join(
            ", ",
            java.util.Collections.nCopies(keys.size(), "?")
        );
        List<Object> arguments = new ArrayList<>(keys);
        arguments.add(timestamp(now));
        JsonNode rows = turso.executeScheduledJobStatement(
            "SELECT lease_key FROM investiq_job_leases "
                + "WHERE lease_key IN (" + placeholders + ") AND expires_at > ? "
                + "ORDER BY lease_key",
            arguments
        );
        if (rows == null || !rows.isArray()) {
            throw new IllegalStateException("Turso returned invalid active lease rows.");
        }
        List<String> active = new ArrayList<>();
        for (JsonNode row : rows) {
            String leaseKey = nullableText(row.path("lease_key"));
            if (leaseKey != null && !leaseKey.isBlank()) {
                active.add(leaseKey);
            }
        }
        return List.copyOf(active);
    }

    @Override
    public boolean tryAcquire(String jobKey, String executionId) {
        Instant now = Instant.now();
        JsonNode rows = turso.executeScheduledJobStatement(
            "INSERT INTO investiq_job_leases "
                + "(lease_key, owner, expires_at, updated_at) "
                + "VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(lease_key) DO UPDATE SET "
                + "owner = excluded.owner, expires_at = excluded.expires_at, "
                + "updated_at = excluded.updated_at "
                + "WHERE investiq_job_leases.expires_at <= ? "
                + "RETURNING lease_key",
            List.of(
                jobKey,
                executionId,
                timestamp(now.plusSeconds(3_600)),
                timestamp(now),
                timestamp(now)
            )
        );
        return rows.isArray() && !rows.isEmpty();
    }

    @Override
    public boolean supportsCrossProcessLeases() {
        return true;
    }

    @Override
    public void recoverExpiredRunningExecutions(Instant now) {
        recoverExpiredRunningExecutions(null, now);
    }

    @Override
    public void recoverExpiredRunningExecutions(String jobKey, Instant now) {
        if (jobKey != null && jobKey.isBlank()) {
            throw new IllegalArgumentException("A scoped job key must not be blank.");
        }
        String jobFilter = jobKey == null ? "" : "AND job_key = ? ";
        List<Object> arguments = new ArrayList<>();
        arguments.add(timestamp(now));
        arguments.add(timestamp(now));
        if (jobKey != null) {
            arguments.add(jobKey);
        }
        arguments.add(timestamp(now));
        turso.executeScheduledJobStatement(
            "UPDATE investiq_job_executions "
                + "SET status = 'FAILED', finished_at = ?, "
                + "error_code = 'INTERRUPTED_LEASE_EXPIRED', "
                + "metadata_json = json_set(COALESCE(metadata_json, '{}'), "
                + "'$.recoveryReason', CASE WHEN EXISTS ("
                + "SELECT 1 FROM investiq_job_leases l "
                + "WHERE l.lease_key = investiq_job_executions.job_key "
                + "AND l.owner <> investiq_job_executions.execution_id "
                + "AND l.expires_at > ?) THEN 'lease-superseded' ELSE 'lease-expired' END) "
                + "WHERE status = 'RUNNING' "
                + jobFilter
                + "AND NOT EXISTS ("
                + "SELECT 1 FROM investiq_job_leases l "
                + "WHERE l.lease_key = investiq_job_executions.job_key "
                + "AND l.owner = investiq_job_executions.execution_id "
                + "AND l.expires_at > ?"
                + ")",
            arguments
        );
    }

    @Override
    public boolean renew(String jobKey, String executionId, Instant expiresAt) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "UPDATE investiq_job_leases SET expires_at = ?, updated_at = ? "
                + "WHERE lease_key = ? AND owner = ? AND expires_at > ? "
                + "RETURNING lease_key",
            List.of(
                timestamp(expiresAt),
                timestamp(Instant.now()),
                jobKey,
                executionId,
                timestamp(Instant.now())
            )
        );
        return rows.isArray() && !rows.isEmpty();
    }

    @Override
    public void save(JobExecution execution) {
        JsonNode rows = turso.executeScheduledJobStatement(
            "INSERT INTO investiq_job_executions "
                + "(execution_id, job_key, source, idempotency_key, status, "
                + "started_at, finished_at, error_code, metadata_json) "
                + "VALUES (?, ?, 'InvestIQ', ?, ?, ?, ?, ?, "
                + "json_object('attempt', ?, 'maxAttempts', ?)) "
                + "ON CONFLICT(job_key, idempotency_key) DO UPDATE SET "
                + "status = excluded.status, finished_at = excluded.finished_at, "
                + "error_code = excluded.error_code, "
                + "metadata_json = excluded.metadata_json "
                + "WHERE investiq_job_executions.execution_id = excluded.execution_id "
                + "AND investiq_job_executions.status = 'RUNNING' "
                + "RETURNING execution_id",
            args(
                execution.executionId(),
                execution.jobKey(),
                execution.idempotencyKey(),
                execution.state().name(),
                timestamp(execution.startedAt()),
                nullableTimestamp(execution.finishedAt()),
                execution.errorCode(),
                execution.attempt(),
                execution.maxAttempts()
            )
        );
        if (!rows.isArray() || rows.isEmpty()) {
            throw new IllegalStateException(
                "Turso did not save the scheduled job execution."
            );
        }
    }

    @Override
    public void release(String jobKey, String executionId) {
        turso.executeScheduledJobStatement(
            "DELETE FROM investiq_job_leases WHERE lease_key = ? AND owner = ?",
            List.of(jobKey, executionId)
        );
    }

    private Optional<JobExecution> firstExecution(JsonNode rows) {
        if (!rows.isArray() || rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(execution(rows.get(0)));
    }

    private JobExecution execution(JsonNode row) {
        return new JobExecution(
            row.path("execution_id").asText(),
            row.path("job_key").asText(),
            row.path("idempotency_key").asText(),
            JobExecutionState.valueOf(row.path("status").asText()),
            row.path("attempt").asInt(),
            row.path("max_attempts").asInt(1),
            Instant.parse(row.path("started_at").asText()),
            parseTimestamp(row.path("finished_at")),
            nullableText(row.path("error_code"))
        );
    }

    private String timestamp(Instant value) {
        if (value == null) {
            throw new IllegalArgumentException("A job timestamp is required.");
        }
        return DATABASE_TIMESTAMP.format(value);
    }

    private String nullableTimestamp(Instant value) {
        return value == null ? null : timestamp(value);
    }

    private Instant parseTimestamp(JsonNode value) {
        return value == null || value.isNull() || value.asText().isBlank()
            ? null
            : Instant.parse(value.asText());
    }

    private String nullableText(JsonNode value) {
        return value == null || value.isNull() ? null : value.asText();
    }

    private List<Object> args(Object... values) {
        return Arrays.asList(values);
    }
}
