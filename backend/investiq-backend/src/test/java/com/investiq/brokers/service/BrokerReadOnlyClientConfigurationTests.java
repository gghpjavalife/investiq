package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;

class BrokerReadOnlyClientConfigurationTests {
    private final ApplicationContextRunner contextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(ReadOnlyClientConfiguration.class);

    @Test
    void enabledReadOnlyIntegrationSelectsHttpBrokerClient() {
        contextRunner
            .withPropertyValues("investiq.brokers.read-only.enabled=true")
            .run(context -> {
                assertThat(context).hasSingleBean(BrokerReadOnlyClient.class);
                assertThat(context.getBean(BrokerReadOnlyClient.class))
                    .isInstanceOf(HttpBrokerReadOnlyClient.class);
            });
    }

    @Test
    void disabledReadOnlyIntegrationSelectsUnavailableClient() {
        contextRunner
            .withPropertyValues("investiq.brokers.read-only.enabled=false")
            .run(context -> {
                assertThat(context).hasSingleBean(BrokerReadOnlyClient.class);
                assertThat(context.getBean(BrokerReadOnlyClient.class))
                    .isInstanceOf(DisabledBrokerReadOnlyClient.class);
            });
    }

    @Configuration(proxyBeanMethods = false)
    @Import({HttpBrokerReadOnlyClient.class, DisabledBrokerReadOnlyClient.class})
    static class ReadOnlyClientConfiguration {
        @Bean
        RestClient.Builder restClientBuilder() {
            return RestClient.builder();
        }

        @Bean
        BrokerOAuthProperties brokerOAuthProperties() {
            return new BrokerOAuthProperties();
        }

        @Bean
        BrokerOAuthService brokerOAuthService() {
            return mock(BrokerOAuthService.class);
        }
    }
}
