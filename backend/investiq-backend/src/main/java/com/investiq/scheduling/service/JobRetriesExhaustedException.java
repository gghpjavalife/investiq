package com.investiq.scheduling.service;

public class JobRetriesExhaustedException extends RuntimeException {
    public JobRetriesExhaustedException(String jobKey) {
        super("Job retries exhausted for " + jobKey + ".");
    }
}
