package com.investiq.brokers.service;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
class BrokerCredentialVaultConfiguration {
    @Bean
    @Profile("local")
    @ConditionalOnProperty(
        name = "investiq.brokers.vault.enabled",
        havingValue = "true"
    )
    LocalBrokerCredentialVaultKeyStore localBrokerCredentialVaultKeyStore(
        @Value("${investiq.brokers.vault.key-file}") Path keyFile,
        @Value("${investiq.brokers.vault.database-path}") Path databasePath,
        @Value("${investiq.brokers.vault.key-base64:}") String keyBase64
    ) {
        return new LocalBrokerCredentialVaultKeyStore(
            keyFile,
            databasePath,
            keyBase64,
            new SecureRandom()
        );
    }

    @Bean
    @Profile("local")
    @ConditionalOnProperty(
        name = "investiq.brokers.vault.enabled",
        havingValue = "true"
    )
    AesGcmCredentialCipher brokerCredentialCipher(
        LocalBrokerCredentialVaultKeyStore keyStore
    ) {
        return new AesGcmCredentialCipher(
            keyStore.loadOrCreateKeyBase64(),
            new SecureRandom()
        );
    }

    @Bean
    @Profile("local")
    @ConditionalOnProperty(
        name = "investiq.brokers.vault.enabled",
        havingValue = "true"
    )
    BrokerCredentialVault localBrokerCredentialVault(
        @Value("${investiq.brokers.vault.database-path}") Path databasePath,
        AesGcmCredentialCipher cipher
    ) {
        return new LocalEncryptedBrokerCredentialVault(
            databasePath,
            cipher,
            Clock.systemUTC()
        );
    }

    @Bean
    @Profile("!local")
    @ConditionalOnProperty(
        name = "investiq.brokers.vault.enabled",
        havingValue = "true"
    )
    Object rejectNonLocalBrokerVault() {
        throw new IllegalStateException(
            "The SQLite broker credential vault is supported only in local mode."
        );
    }
}
