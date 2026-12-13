package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class LocalEncryptedBrokerCredentialVaultTests {
    @TempDir
    Path tempDirectory;

    @Test
    void storesEncryptedRecordsAndSurvivesVaultRecreation() throws Exception {
        Path database = tempDirectory.resolve("isolated-vault.sqlite3");
        byte[] key = testKey(10);
        LocalEncryptedBrokerCredentialVault first = vault(database, key, fixedClock());
        BrokerSecret input = credentials("persisted-synthetic-token", null);

        first.store(owner("owner-a"), BrokerId.UPSTOX, input);
        input.close();

        byte[] fileBytes = Files.readAllBytes(database);
        String databaseContents = new String(
            fileBytes,
            java.nio.charset.StandardCharsets.ISO_8859_1
        );
        Arrays.fill(fileBytes, (byte) 0);
        assertThat(databaseContents).doesNotContain("persisted-synthetic-token");

        LocalEncryptedBrokerCredentialVault afterRestart = vault(database, key, fixedClock());
        try (BrokerSecret restored = afterRestart.load(
            owner("owner-a"),
            BrokerId.UPSTOX
        ).orElseThrow()) {
            assertThat(new String(restored.credential("access_token")))
                .isEqualTo("persisted-synthetic-token");
        }
    }

    @Test
    void isolatesRecordsByOwnerAndBroker() {
        var vault = vault(
            tempDirectory.resolve("owner-isolation.sqlite3"),
            testKey(11),
            fixedClock()
        );
        BrokerSecret input = credentials("owner-a-token", null);
        vault.store(owner("owner-a"), BrokerId.UPSTOX, input);
        input.close();

        assertThat(vault.load(owner("owner-b"), BrokerId.UPSTOX)).isEmpty();
        assertThat(vault.load(owner("owner-a"), BrokerId.ZERODHA)).isEmpty();
        try (BrokerSecret stored = vault.load(
            owner("owner-a"),
            BrokerId.UPSTOX
        ).orElseThrow()) {
            assertThat(new String(stored.credential("access_token")))
                .isEqualTo("owner-a-token");
        }
    }

    @Test
    void expiredRecordIsNotReturned() {
        var clock = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);
        var vault = vault(tempDirectory.resolve("expiry.sqlite3"), testKey(12), clock);
        BrokerSecret input = credentials(
            "expired-synthetic-token",
            Instant.parse("2026-12-13T09:59:59Z")
        );
        vault.store(owner("owner-a"), BrokerId.DHAN, input);
        input.close();

        assertThat(vault.load(owner("owner-a"), BrokerId.DHAN)).isEmpty();
    }

    @Test
    void updatesAndRevokesOnlyTheRequestedOwnerBrokerRecord() {
        var vault = vault(
            tempDirectory.resolve("update-revoke.sqlite3"),
            testKey(13),
            fixedClock()
        );
        BrokerSecret initial = credentials("old-synthetic-token", null);
        vault.store(owner("owner-a"), BrokerId.ANGEL_ONE, initial);
        initial.close();
        BrokerSecret replacement = credentials("new-synthetic-token", null);
        vault.store(owner("owner-a"), BrokerId.ANGEL_ONE, replacement);
        replacement.close();
        BrokerSecret otherOwner = credentials("other-owner-token", null);
        vault.store(owner("owner-b"), BrokerId.ANGEL_ONE, otherOwner);
        otherOwner.close();

        try (BrokerSecret updated = vault.load(
            owner("owner-a"),
            BrokerId.ANGEL_ONE
        ).orElseThrow()) {
            assertThat(new String(updated.credential("access_token")))
                .isEqualTo("new-synthetic-token");
        }

        vault.revoke(owner("owner-a"), BrokerId.ANGEL_ONE);
        assertThat(vault.load(owner("owner-a"), BrokerId.ANGEL_ONE)).isEmpty();
        try (BrokerSecret other = vault.load(
            owner("owner-b"),
            BrokerId.ANGEL_ONE
        ).orElseThrow()) {
            assertThat(new String(other.credential("access_token")))
                .isEqualTo("other-owner-token");
        }
    }

    @Test
    void aiCredentialsUseTheEncryptedNamespaceAndWithdrawWithoutTouchingBrokerRows()
        throws Exception {
        Path database = tempDirectory.resolve("ai-credential-namespace.sqlite3");
        var vault = vault(database, testKey(18), fixedClock());
        String aiCredentialId = "AI_PROVIDER:00000000-0000-4000-8000-000000000001";
        BrokerSecret aiCredential = new BrokerSecret(Map.of(
            "api_key", "synthetic-gemini-api-key".toCharArray(),
            "provider_id", "GEMINI".toCharArray()
        ), null);
        vault.store(owner("owner-a"), aiCredentialId, aiCredential);
        aiCredential.close();
        BrokerSecret brokerCredential = credentials("synthetic-broker-token", null);
        vault.store(owner("owner-a"), BrokerId.UPSTOX, brokerCredential);
        brokerCredential.close();
        BrokerSecret otherOwnerCredential = new BrokerSecret(Map.of(
            "api_key", "other-owner-synthetic-key".toCharArray(),
            "provider_id", "GEMINI".toCharArray()
        ), null);
        vault.store(owner("owner-b"), aiCredentialId, otherOwnerCredential);
        otherOwnerCredential.close();

        assertThat(Files.readString(
            database,
            java.nio.charset.StandardCharsets.ISO_8859_1
        )).doesNotContain("synthetic-gemini-api-key");
        try (BrokerSecret stored = vault.load(owner("owner-a"), aiCredentialId).orElseThrow()) {
            assertThat(new String(stored.credential("api_key")))
                .isEqualTo("synthetic-gemini-api-key");
        }

        vault.deleteByPrefix(owner("owner-a"), "AI_PROVIDER:");

        assertThat(vault.load(owner("owner-a"), aiCredentialId)).isEmpty();
        try (BrokerSecret storedBroker = vault.load(owner("owner-a"), BrokerId.UPSTOX).orElseThrow()) {
            assertThat(new String(storedBroker.credential("access_token")))
                .isEqualTo("synthetic-broker-token");
        }
        try (BrokerSecret otherOwner = vault.load(owner("owner-b"), aiCredentialId).orElseThrow()) {
            assertThat(new String(otherOwner.credential("api_key")))
                .isEqualTo("other-owner-synthetic-key");
        }
    }

    @Test
    void refusesToInitializeAnUnrelatedSqliteDatabase() throws Exception {
        Path database = tempDirectory.resolve("unrelated.sqlite3");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            "jdbc:sqlite:" + database
        );
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE user_data (value TEXT NOT NULL)");
            statement.execute("INSERT INTO user_data (value) VALUES ('preserve')");
        }

        assertThatThrownBy(() -> vault(database, testKey(14), fixedClock()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Refusing to initialize");
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT value FROM user_data")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString(1)).isEqualTo("preserve");
        }
    }

    @Test
    void createsVaultDatabaseWithOwnerOnlyPermissionsOnPosixFilesystems() throws Exception {
        Assumptions.assumeTrue(
            Files.getFileStore(tempDirectory).supportsFileAttributeView("posix")
        );
        Path database = tempDirectory.resolve("restricted-vault.sqlite3");
        vault(database, testKey(17), fixedClock());

        assertThat(Files.getPosixFilePermissions(database))
            .containsExactlyInAnyOrder(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE
            );
    }

    @Test
    void disabledVaultCreatesNoDatabaseAndEnabledVaultRequiresKey() {
        Path disabledDatabase = tempDirectory.resolve("disabled.sqlite3");
        new ApplicationContextRunner()
            .withUserConfiguration(BrokerCredentialVaultConfiguration.class)
            .withPropertyValues(
                "spring.profiles.active=local",
                "investiq.brokers.vault.enabled=false",
                "investiq.brokers.vault.database-path=" + disabledDatabase
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(BrokerCredentialVault.class);
                assertThat(Files.exists(disabledDatabase)).isFalse();
            });

        new ApplicationContextRunner()
            .withUserConfiguration(BrokerCredentialVaultConfiguration.class)
            .withPropertyValues(
                "spring.profiles.active=local",
                "investiq.brokers.vault.enabled=true",
                "investiq.brokers.vault.database-path="
                    + tempDirectory.resolve("missing-key.sqlite3")
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("encryption key is missing");
            });
    }

    @Test
    void localSqliteVaultIsRejectedOutsideLocalProfile() {
        new ApplicationContextRunner()
            .withUserConfiguration(BrokerCredentialVaultConfiguration.class)
            .withPropertyValues(
                "spring.profiles.active=oidc",
                "investiq.brokers.vault.enabled=true"
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasStackTraceContaining("supported only in local mode");
            });
    }

    @Test
    void wrongKeyCannotReadPersistedCredential() {
        Path database = tempDirectory.resolve("wrong-key.sqlite3");
        LocalEncryptedBrokerCredentialVault original = vault(
            database,
            testKey(15),
            fixedClock()
        );
        BrokerSecret input = credentials("wrong-key-synthetic-token", null);
        original.store(owner("owner-a"), BrokerId.UPSTOX, input);
        input.close();

        LocalEncryptedBrokerCredentialVault wrongKeyVault = vault(
            database,
            testKey(16),
            fixedClock()
        );
        assertThatThrownBy(() -> wrongKeyVault.load(owner("owner-a"), BrokerId.UPSTOX))
            .isInstanceOf(CredentialVaultException.class)
            .hasMessageContaining("could not be authenticated");
    }

    private LocalEncryptedBrokerCredentialVault vault(Path path, byte[] key, Clock clock) {
        return new LocalEncryptedBrokerCredentialVault(
            path,
            new AesGcmCredentialCipher(Base64.getEncoder().encodeToString(key), new SecureRandom()),
            clock
        );
    }

    private BrokerSecret credentials(String token, Instant expiresAt) {
        return new BrokerSecret(Map.of("access_token", token.toCharArray()), expiresAt);
    }

    private VerifiedOwnerScope owner(String subject) {
        Jwt jwt = Jwt.withTokenValue("synthetic-test-token")
            .header("alg", "RS256")
            .issuer("https://issuer.example")
            .subject(subject)
            .build();
        return new AuthenticatedOwnerResolver("oidc")
            .resolveScope(new JwtAuthenticationToken(
                jwt,
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                subject
            ));
    }

    private byte[] testKey(int seed) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) seed);
        return bytes;
    }

    private Clock fixedClock() {
        return Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);
    }
}
