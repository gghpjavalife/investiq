package com.investiq.scheduling.service;

public class RetryableJobException extends RuntimeException {
    public RetryableJobException(String message) {
        super(message);
    }
}
