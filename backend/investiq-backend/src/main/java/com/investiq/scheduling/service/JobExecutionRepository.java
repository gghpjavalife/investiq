package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import java.time.Instant;
import java.util.Optional;

public interface JobExecutionRepository {
    Optional<JobExecution> findByIdempotencyKey(String jobKey, String idempotencyKey);

    Optional<JobExecution> findLatest(String jobKey);

    boolean tryAcquire(String jobKey, String executionId);

    default boolean supportsCrossProcessLeases() {
        return false;
    }

    default boolean renew(String jobKey, String executionId, Instant expiresAt) {
        return true;
    }

    default void recoverExpiredRunningExecutions(Instant now) {
    }

    void save(JobExecution execution);

    void release(String jobKey, String executionId);
}
