package com.investiq.marketdata.persistence;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "investiq.migration")
public class LegacyMigrationProperties {
    public enum Mode {
        DRY_RUN,
        RESUME,
        VALIDATE_ONLY
    }

    private boolean enabled;
    private int batchSize = 100;
    private int maxBatchBytes = 4 * 1024 * 1024;
    private String migrationId = "legacy-gghp-v1";
    private Mode mode = Mode.DRY_RUN;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        if (batchSize < 1 || batchSize > 500) {
            throw new IllegalArgumentException("Migration batch size must be between 1 and 500.");
        }
        this.batchSize = batchSize;
    }

    public int getMaxBatchBytes() {
        return maxBatchBytes;
    }

    public void setMaxBatchBytes(int maxBatchBytes) {
        if (maxBatchBytes < 1_024 || maxBatchBytes > 32 * 1024 * 1024) {
            throw new IllegalArgumentException(
                "Migration batch byte limit must be between 1024 and 33554432."
            );
        }
        this.maxBatchBytes = maxBatchBytes;
    }

    public String getMigrationId() {
        return migrationId;
    }

    public void setMigrationId(String migrationId) {
        if (migrationId == null || migrationId.isBlank()) {
            throw new IllegalArgumentException("A migration ID is required.");
        }
        this.migrationId = migrationId.trim();
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        if (mode == null) {
            throw new IllegalArgumentException("A migration mode is required.");
        }
        this.mode = mode;
    }
}
