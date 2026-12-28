package com.investiq.scheduling.model;

public enum JobExecutionState {
    DISABLED,
    IDLE,
    RUNNING,
    SUCCEEDED,
    FAILED,
    SKIPPED_OVERLAP,
    SKIPPED_MARKET_CLOSED,
    SKIPPED_CALENDAR_UNKNOWN,
    SKIPPED_DEPENDENCY
}
