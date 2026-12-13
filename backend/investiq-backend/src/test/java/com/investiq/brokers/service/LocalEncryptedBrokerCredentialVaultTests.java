package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.brokers.model.BrokerConfigurationRequest;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import com.investiq.settings.service.UserProfileSettingsService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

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
    void disabledVaultCreatesNoDatabaseAndEnabledVaultGeneratesProtectedKey() throws Exception {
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
                "investiq.brokers.vault.database-path=" + tempDirectory.resolve("generated.sqlite3"),
                "investiq.brokers.vault.key-file="
                    + tempDirectory.resolve("vault-key").resolve("broker-vault.key"),
                "investiq.brokers.vault.key-base64="
            )
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(BrokerCredentialVault.class);
                assertThat(Files.size(
                    tempDirectory.resolve("vault-key").resolve("broker-vault.key")
                )).isEqualTo(32);
            });
    }

    @Test
    void generatedKeyMakesSettingsAvailableAndPersistsConfigurationAcrossRestart()
        throws Exception {
        Path database = tempDirectory.resolve("settings-restart.sqlite3");
        Path keyFile = tempDirectory.resolve("settings-key").resolve("broker-vault.key");
        localVaultContext(database, keyFile).run(context -> {
            assertThat(context).hasNotFailed();
            var service = configurationService(context.getBean(BrokerCredentialVault.class));
            VerifiedOwnerScope localOwner = localOwner();

            assertThat(service.status(localOwner, BrokerId.UPSTOX).credentialStorageAvailable())
                .isTrue();
            DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
            beanFactory.registerSingleton(
                "localBrokerCredentialVault",
                context.getBean(BrokerCredentialVault.class)
            );
            var profileService = new UserProfileSettingsService(
                beanFactory.getBeanProvider(BrokerCredentialVault.class)
            );
            assertThat(profileService.load(localOwner).credentialStorageAvailable()).isTrue();
            var saved = service.save(
                localOwner,
                BrokerId.UPSTOX,
                new BrokerConfigurationRequest(true, Map.of(
                    "api_key", "synthetic-upstox-key",
                    "api_secret", "synthetic-upstox-secret"
                ))
            );
            assertThat(saved.configured()).isTrue();
            assertThat(json(saved))
                .doesNotContain("synthetic-upstox");
        });
        byte[] firstKey = Files.readAllBytes(keyFile);

        try {
            localVaultContext(database, keyFile).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(BrokerCredentialVault.class);
                assertThat(sameKey(firstKey, keyFile)).isTrue();
                assertThat(configurationService(context.getBean(BrokerCredentialVault.class))
                    .status(localOwner(), BrokerId.UPSTOX).configured()).isTrue();
            });
        } finally {
            Arrays.fill(firstKey, (byte) 0);
        }
        assertOwnerOnlyKeyPermissions(keyFile);
    }

    @Test
    void missingKeyDoesNotGenerateReplacementForExistingVaultDatabase() throws Exception {
        Path database = tempDirectory.resolve("existing-data.sqlite3");
        Path keyFile = tempDirectory.resolve("missing-key").resolve("broker-vault.key");
        var existingVault = vault(database, testKey(19), fixedClock());
        BrokerSecret input = credentials("existing-synthetic-token", null);
        existingVault.store(owner("owner-a"), BrokerId.UPSTOX, input);
        input.close();
        byte[] databaseBefore = Files.readAllBytes(database);

        assertThatThrownBy(() -> new LocalBrokerCredentialVaultKeyStore(
            keyFile,
            database,
            "",
            new SecureRandom()
        ).loadOrCreateKeyBase64())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("refusing to generate a replacement key");

        assertThat(Files.exists(keyFile)).isFalse();
        try {
            assertThat(MessageDigest.isEqual(databaseBefore, Files.readAllBytes(database))).isTrue();
        } finally {
            Arrays.fill(databaseBefore, (byte) 0);
        }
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

        assertThatThrownBy(() -> vault(database, testKey(16), fixedClock()))
            .isInstanceOf(CredentialVaultException.class)
            .hasMessageContaining("could not be authenticated");
    }

    private ApplicationContextRunner localVaultContext(Path database, Path keyFile) {
        return new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(BrokerCredentialVaultConfiguration.class)
            .withPropertyValues(
                "spring.profiles.active=local",
                "investiq.brokers.vault.database-path=" + database,
                "investiq.brokers.vault.key-file=" + keyFile,
                "investiq.brokers.vault.key-base64="
            );
    }

    private BrokerConfigurationService configurationService(BrokerCredentialVault vault) {
        return new BrokerConfigurationService(() -> vault);
    }

    private String json(Object value) {
        return new ObjectMapper().valueToTree(value).toString();
    }

    private boolean sameKey(byte[] expected, Path keyFile) throws Exception {
        try {
            byte[] actual = Files.readAllBytes(keyFile);
            try {
                return MessageDigest.isEqual(expected, actual);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        } catch (java.io.IOException exception) {
            throw new AssertionError("Could not read the generated test key file.", exception);
        }
    }

    private VerifiedOwnerScope localOwner() {
        return new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user",
                "",
                AuthorityUtils.NO_AUTHORITIES
            )
        );
    }

    private void assertOwnerOnlyKeyPermissions(Path keyFile) throws Exception {
        Path directory = keyFile.getParent();
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            assertThat(Files.getPosixFilePermissions(directory))
                .containsExactlyInAnyOrder(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
                );
            assertThat(Files.getPosixFilePermissions(keyFile))
                .containsExactlyInAnyOrder(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
                );
            return;
        }
        assertOwnerOnlyAcl(directory);
        assertOwnerOnlyAcl(keyFile);
    }

    private void assertOwnerOnlyAcl(Path path) throws Exception {
        AclFileAttributeView aclView = Files.getFileAttributeView(
            path,
            AclFileAttributeView.class
        );
        Assumptions.assumeTrue(aclView != null);
        var owner = Files.getOwner(path);
        assertThat(aclView.getAcl()).hasSize(1);
        assertThat(aclView.getAcl().get(0).principal()).isEqualTo(owner);
        assertThat(aclView.getAcl().get(0).permissions())
            .containsAll(EnumSet.allOf(AclEntryPermission.class));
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
