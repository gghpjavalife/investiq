package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import java.time.Instant;
import java.util.Optional;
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
    public boolean tryAcquire(String jobKey, String executionId) {
        return activeOwners.putIfAbsent(jobKey, executionId) == null;
    }

    @Override
    public boolean renew(String jobKey, String executionId, Instant expiresAt) {
        return executionId.equals(activeOwners.get(jobKey));
    }

    @Override
    public void save(JobExecution execution) {
        executionsByKey.put(
            index(execution.jobKey(), execution.idempotencyKey()),
            execution
        );
        latestByJob.put(execution.jobKey(), execution);
    }

    @Override
    public void release(String jobKey, String executionId) {
        activeOwners.remove(jobKey, executionId);
    }

    @Override
    public void recoverExpiredRunningExecutions(Instant now) {
        for (JobExecution execution : executionsByKey.values()) {
            if (execution.state() == com.investiq.scheduling.model.JobExecutionState.RUNNING
                && !activeOwners.containsKey(execution.jobKey())) {
                save(new JobExecution(
                    execution.executionId(),
                    execution.jobKey(),
                    execution.idempotencyKey(),
                    com.investiq.scheduling.model.JobExecutionState.FAILED,
                    execution.attempt(),
                    execution.maxAttempts(),
                    execution.startedAt(),
                    now,
                    "INTERRUPTED_NO_ACTIVE_LEASE"
                ));
            }
        }
    }

    private String index(String jobKey, String idempotencyKey) {
        return jobKey + ":" + idempotencyKey;
    }
}
