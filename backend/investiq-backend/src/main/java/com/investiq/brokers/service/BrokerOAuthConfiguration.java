package com.investiq.brokers.service;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BrokerOAuthProperties.class)
class BrokerOAuthConfiguration {
}
