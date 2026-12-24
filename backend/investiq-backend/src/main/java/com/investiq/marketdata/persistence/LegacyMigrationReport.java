package com.investiq.marketdata.persistence;

import java.util.List;

public record LegacyMigrationReport(
    String migrationId,
    String mode,
    String status,
    List<TableResult> tables
) {
    public record TableResult(
        String sourceTable,
        String status,
        long sourceRowsRead,
        long destinationRowsVerified,
        long tombstonesDetected,
        String sourceFingerprint,
        String validationCode
    ) {
    }
}
