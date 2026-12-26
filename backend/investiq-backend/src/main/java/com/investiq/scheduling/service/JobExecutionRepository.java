package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import com.investiq.scheduling.model.JobExecutionState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface JobExecutionRepository {
    Optional<JobExecution> findByIdempotencyKey(String jobKey, String idempotencyKey);

    Optional<JobExecution> findLatest(String jobKey);

    default List<JobExecution> findRunningExecutions(String jobKey) {
        return findLatest(jobKey)
            .filter(execution -> execution.state() == JobExecutionState.RUNNING)
            .map(List::of)
            .orElseGet(List::of);
    }

    List<String> findActiveLeaseKeys(List<String> leaseKeys, Instant now);

    boolean tryAcquire(String jobKey, String executionId);

    default boolean supportsCrossProcessLeases() {
        return false;
    }

    default boolean renew(String jobKey, String executionId, Instant expiresAt) {
        return true;
    }

    default void recoverExpiredRunningExecutions(Instant now) {
    }

    default void recoverExpiredRunningExecutions(String jobKey, Instant now) {
        recoverExpiredRunningExecutions(now);
    }

    void save(JobExecution execution);

    void release(String jobKey, String executionId);
}
