package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.InvestiqBackendApplication;
import com.investiq.scheduling.config.MarketDataPipelineScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    classes = InvestiqBackendApplication.class,
    properties = {
        "investiq.scheduling.enabled=false",
        "investiq.migration.enabled=false"
    }
)
@ActiveProfiles("local")
class UpstoxHistoryVerifierContextIsolationTests {
    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void normalApplicationStartsWithOnlyTheComponentScannedCalendarSource() {
        assertThat(applicationContext.getBeansOfType(VersionedMarketTradingCalendarSource.class)
            .keySet())
            .containsExactly("versionedMarketTradingCalendarSource");
        assertThat(applicationContext.containsBean("verifierCalendarSource")).isFalse();
        assertThat(applicationContext.getBeansOfType(MarketDataPipelineScheduler.class)).isEmpty();
    }

    @Test
    void verifierConfigurationIsAvailableOnlyInItsIsolatedProfile() {
        new ApplicationContextRunner()
            .withInitializer(context ->
                context.getEnvironment().setActiveProfiles("upstox-history-verifier"))
            .withUserConfiguration(
                UpstoxHistoryAvailabilityVerifier.VerifierConfiguration.class
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBeansOfType(VersionedMarketTradingCalendarSource.class)
                    .keySet())
                    .containsExactly("verifierCalendarSource");
                assertThat(context.getBeansOfType(UpstoxYahooMarketDataSource.class))
                    .containsOnlyKeys("verifierUpstoxSource");
                assertThat(context.getBeansOfType(MarketTradingCalendarService.class)).isEmpty();
                assertThat(context.getBeansOfType(MarketDataPipelineService.class)).isEmpty();
            });
    }
}
