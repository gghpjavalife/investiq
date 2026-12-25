package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class UpstoxAnalyticsTokenConfigurationTests {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withUserConfiguration(TokenProbeConfiguration.class);

    @Test
    void bindsConfiguredAnalyticsTokenFromInvestiqResearchProperty() {
        contextRunner
            .withPropertyValues(
                "investiq.research.turso.analytics-token=synthetic-analytics-token"
            )
            .run(context -> assertThat(context.getBean(TokenProbe.class).value())
                .isEqualTo("synthetic-analytics-token"));
    }

    @Configuration(proxyBeanMethods = false)
    static class TokenProbeConfiguration {
        @Bean
        TokenProbe tokenProbe(
            @Value("${investiq.research.turso.analytics-token:}") String value
        ) {
            return new TokenProbe(value);
        }
    }

    private record TokenProbe(String value) {
    }
}
