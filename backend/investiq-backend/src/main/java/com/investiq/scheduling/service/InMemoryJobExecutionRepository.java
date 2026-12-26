package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Repository
@ConditionalOnProperty(
    name = "investiq.scheduling.execution-store",
    havingValue = "memory",
    matchIfMissing = true
)
public class InMemoryJobExecutionRepository implements JobExecutionRepository {
    private final ConcurrentMap<String, JobExecution> executionsByKey =
        new ConcurrentHashMap<>();
    private final ConcurrentMap<String, JobExecution> latestByJob =
        new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> activeOwners =
        new ConcurrentHashMap<>();

    @Override
    public Optional<JobExecution> findByIdempotencyKey(
        String jobKey,
        String idempotencyKey
    ) {
        return Optional.ofNullable(executionsByKey.get(index(jobKey, idempotencyKey)));
    }

    @Override
    public Optional<JobExecution> findLatest(String jobKey) {
        return Optional.ofNullable(latestByJob.get(jobKey));
    }

    @Override
    public List<JobExecution> findRunningExecutions(String jobKey) {
        return executionsByKey.values().stream()
            .filter(execution -> execution.jobKey().equals(jobKey))
            .filter(execution -> execution.state() == JobExecutionState.RUNNING)
            .toList();
    }

    @Override
    public List<String> findActiveLeaseKeys(List<String> leaseKeys, Instant now) {
        if (leaseKeys == null || leaseKeys.isEmpty()) {
            return List.of();
        }
        return leaseKeys.stream()
            .filter(activeOwners::containsKey)
            .distinct()
            .sorted()
            .toList();
    }

    @Override
    public boolean tryAcquire(String jobKey, String executionId) {
        return activeOwners.putIfAbsent(jobKey, executionId) == null;
    }

    @Override
    public boolean renew(String jobKey, String executionId, Instant expiresAt) {
        return executionId.equals(activeOwners.get(jobKey));
    }

    @Override
    public void save(JobExecution execution) {
        String executionKey = index(execution.jobKey(), execution.idempotencyKey());
        JobExecution existing = executionsByKey.get(executionKey);
        if (existing != null
            && (existing.state() != JobExecutionState.RUNNING
                || !existing.executionId().equals(execution.executionId()))) {
            throw new IllegalStateException(
                "A terminal or differently-owned job execution cannot be overwritten."
            );
        }
        executionsByKey.put(executionKey, execution);
        latestByJob.compute(execution.jobKey(), (jobKey, latest) ->
            latest == null
                || latest.executionId().equals(execution.executionId())
                || execution.startedAt().isAfter(latest.startedAt())
                || (execution.startedAt().equals(latest.startedAt())
                    && execution.state() == JobExecutionState.RUNNING
                    && latest.state() != JobExecutionState.RUNNING)
                ? execution
                : latest
        );
    }

    @Override
    public void release(String jobKey, String executionId) {
        activeOwners.remove(jobKey, executionId);
    }

    @Override
    public void recoverExpiredRunningExecutions(Instant now) {
        recoverRunningExecutions(now, execution -> true);
    }

    @Override
    public void recoverExpiredRunningExecutions(String jobKey, Instant now) {
        recoverRunningExecutions(now, execution -> execution.jobKey().equals(jobKey));
    }

    private void recoverRunningExecutions(Instant now, Predicate<JobExecution> inScope) {
        for (JobExecution execution : executionsByKey.values()) {
            if (execution.state() == JobExecutionState.RUNNING
                && inScope.test(execution)
                && !execution.executionId().equals(activeOwners.get(execution.jobKey()))) {
                save(new JobExecution(
                    execution.executionId(),
                    execution.jobKey(),
                    execution.idempotencyKey(),
                    com.investiq.scheduling.model.JobExecutionState.FAILED,
                    execution.attempt(),
                    execution.maxAttempts(),
                    execution.startedAt(),
                    now,
                    "INTERRUPTED_LEASE_EXPIRED"
                ));
            }
        }
    }

    private String index(String jobKey, String idempotencyKey) {
        return jobKey + ":" + idempotencyKey;
    }
}
