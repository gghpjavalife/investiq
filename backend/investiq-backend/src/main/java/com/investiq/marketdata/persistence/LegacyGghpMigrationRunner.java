package com.investiq.marketdata.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class LegacyGghpMigrationRunner implements ApplicationRunner {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(LegacyGghpMigrationRunner.class);

    private final LegacyMigrationProperties properties;
    private final LegacyGghpMigrationService migrationService;
    private final ObjectMapper objectMapper;

    public LegacyGghpMigrationRunner(
        LegacyMigrationProperties properties,
        LegacyGghpMigrationService migrationService,
        ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.migrationService = migrationService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (!arguments.containsOption("investiq-migration")) {
            return;
        }
        if (!properties.isEnabled()) {
            throw new IllegalStateException(
                "Legacy migration was explicitly requested but is disabled."
            );
        }
        LegacyMigrationReport report = migrationService.run(properties.getMode());
        try {
            LOGGER.info(
                "legacy_migration_report={}",
                objectMapper.writeValueAsString(report)
            );
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Migration report serialization failed.", exception);
        }
        if (!"SUCCEEDED".equals(report.status())
            && !"DRY_RUN".equals(report.status())
            && !"VALIDATED".equals(report.status())
            && !"VALIDATED_WITH_TOMBSTONES".equals(report.status())) {
            throw new IllegalStateException(
                "Legacy migration finished with status " + report.status() + "."
            );
        }
    }
}
