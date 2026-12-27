package com.investiq.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

class LocalLoggingConfigurationTests {
    @Test
    void configuresBoundedFileLoggingOnlyInLocalProfile() throws IOException {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        List<PropertySource<?>> local = loader.load(
            "application-local",
            new ClassPathResource("application-local.yml")
        );
        List<PropertySource<?>> defaults = loader.load(
            "application",
            new ClassPathResource("application.yml")
        );

        assertThat(local.get(0).getProperty("logging.file.name"))
            .isEqualTo("logs/investiq-backend.log");
        assertThat(local.get(0).getProperty(
            "logging.logback.rollingpolicy.file-name-pattern"
        )).isEqualTo("logs/investiq-backend.%d{yyyy-MM-dd}.%i.log.gz");
        assertThat(local.get(0).getProperty(
            "logging.logback.rollingpolicy.max-file-size"
        )).isEqualTo("10MB");
        assertThat(String.valueOf(local.get(0).getProperty(
            "logging.logback.rollingpolicy.max-history"
        ))).isEqualTo("14");
        assertThat(local.get(0).getProperty(
            "logging.logback.rollingpolicy.total-size-cap"
        )).isEqualTo("100MB");
        assertThat(local.get(0).getProperty(
            "investiq.logging.pipeline-failures-enabled"
        )).isEqualTo(true);
        assertThat(defaults.get(0).getProperty("logging.file.name")).isNull();
        assertThat(defaults.get(0).getProperty(
            "investiq.logging.pipeline-failures-enabled"
        )).isNull();
    }
}
