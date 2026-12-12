package com.investiq.scheduling.service;

import com.investiq.scheduling.model.JobExecution;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

@Repository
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

    private String index(String jobKey, String idempotencyKey) {
        return jobKey + ":" + idempotencyKey;
    }
}
