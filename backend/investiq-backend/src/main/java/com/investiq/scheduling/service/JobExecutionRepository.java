package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import java.util.Optional;

public interface JobExecutionRepository {
    Optional<JobExecution> findByIdempotencyKey(String jobKey, String idempotencyKey);

    Optional<JobExecution> findLatest(String jobKey);

    boolean tryAcquire(String jobKey, String executionId);

    void save(JobExecution execution);

    void release(String jobKey, String executionId);
}
