package com.investiq.brokers.service;

import com.investiq.brokers.service.AesGcmCredentialCipher.EncryptedCredential;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.VerifiedOwnerScope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

final class LocalEncryptedBrokerCredentialVault implements BrokerCredentialVault {
    private static final int APPLICATION_ID = 0x49514256;
    private static final int SCHEMA_VERSION = 1;
    private final JdbcTemplate jdbc;
    private final AesGcmCredentialCipher cipher;
    private final Clock clock;

    LocalEncryptedBrokerCredentialVault(
        Path databasePath,
        AesGcmCredentialCipher cipher,
        Clock clock
    ) {
        this.cipher = cipher;
        this.clock = clock;
        Path absolutePath = preparePath(databasePath);
        DataSource dataSource = createDataSource(absolutePath);
        this.jdbc = new JdbcTemplate(dataSource);
        initializeSchema(dataSource);
        verifyStoredCredentialRecords();
    }

    @Override
    public Optional<BrokerSecret> load(VerifiedOwnerScope owner, String credentialId) {
        validateScope(owner, credentialId);
        String ownerId = owner.value();
        try {
            List<StoredCredential> rows = jdbc.query(
                """
                    SELECT nonce, ciphertext, expires_at
                    FROM broker_credentials
                    WHERE owner_id = ? AND broker_id = ?
                    """,
                (result, rowNumber) -> new StoredCredential(
                    result.getBytes("nonce"),
                    result.getBytes("ciphertext"),
                    result.getLong("expires_at"),
                    result.wasNull()
                ),
                ownerId,
                credentialId
            );
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            StoredCredential stored = rows.get(0);
            long expiryMillis = stored.expiryNull() ? -1L : stored.expiryMillis();
            if (expiryMillis >= 0 && expiryMillis <= clock.millis()) {
                return Optional.empty();
            }
            return Optional.of(cipher.decrypt(
                ownerId,
                credentialId,
                stored.nonce(),
                stored.ciphertext(),
                expiryMillis
            ));
        } catch (CredentialVaultException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new CredentialVaultException(
                "The local credential vault could not retrieve this broker record."
            );
        }
    }

    @Override
    public CredentialMetadata metadata(VerifiedOwnerScope owner, String credentialId) {
        validateScope(owner, credentialId);
        try {
            List<CredentialMetadata> rows = jdbc.query(
                """
                    SELECT expires_at
                    FROM broker_credentials
                    WHERE owner_id = ? AND broker_id = ?
                    """,
                (result, rowNumber) -> {
                    long expiresAt = result.getLong("expires_at");
                    return new CredentialMetadata(
                        true,
                        result.wasNull() ? null : java.time.Instant.ofEpochMilli(expiresAt)
                    );
                },
                owner.value(),
                credentialId
            );
            return rows.isEmpty() ? new CredentialMetadata(false, null) : rows.get(0);
        } catch (RuntimeException exception) {
            throw new CredentialVaultException(
                "The local credential vault could not retrieve broker status."
            );
        }
    }

    @Override
    public void store(VerifiedOwnerScope owner, String credentialId, BrokerSecret secret) {
        validateScope(owner, credentialId);
        if (secret == null) {
            throw new IllegalArgumentException("A credential record is required.");
        }
        String ownerId = owner.value();
        EncryptedCredential encrypted = cipher.encrypt(ownerId, credentialId, secret);
        try {
            jdbc.update(
                """
                    INSERT INTO broker_credentials (
                        owner_id, broker_id, nonce, ciphertext, expires_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(owner_id, broker_id) DO UPDATE SET
                        nonce = excluded.nonce,
                        ciphertext = excluded.ciphertext,
                        expires_at = excluded.expires_at,
                        updated_at = excluded.updated_at
                    """,
                ownerId,
                    credentialId,
                encrypted.nonce(),
                encrypted.ciphertext(),
                encrypted.expiryMillis() < 0 ? null : encrypted.expiryMillis(),
                clock.millis()
            );
        } catch (RuntimeException exception) {
            throw new CredentialVaultException(
                "The local credential vault could not store this record."
            );
        }
    }

    @Override
    public void delete(VerifiedOwnerScope owner, String credentialId) {
        validateScope(owner, credentialId);
        try {
            jdbc.update(
                "DELETE FROM broker_credentials WHERE owner_id = ? AND broker_id = ?",
                owner.value(),
                credentialId
            );
        } catch (RuntimeException exception) {
            throw new CredentialVaultException(
                "The local credential vault could not revoke this record."
            );
        }
    }

    @Override
    public void deleteByPrefix(VerifiedOwnerScope owner, String credentialIdPrefix) {
        validateScope(owner, credentialIdPrefix);
        try {
            jdbc.update(
                """
                    DELETE FROM broker_credentials
                    WHERE owner_id = ? AND substr(broker_id, 1, ?) = ?
                    """,
                owner.value(),
                credentialIdPrefix.length(),
                credentialIdPrefix
            );
        } catch (RuntimeException exception) {
            throw new CredentialVaultException(
                "The local credential vault could not revoke these records."
            );
        }
    }

    private Path preparePath(Path databasePath) {
        if (databasePath == null) {
            throw new IllegalStateException("A local credential vault database path is required.");
        }
        Path absolutePath = databasePath.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(absolutePath)) {
            throw new IllegalStateException(
                "The local credential vault database must not be a symbolic link."
            );
        }
        try {
            Path parent = absolutePath.getParent();
            if (parent == null) {
                throw new IllegalStateException(
                    "The local credential vault database path is invalid."
                );
            }
            Files.createDirectories(parent);
            if (Files.exists(absolutePath, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(absolutePath, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalStateException(
                        "The local credential vault path is not a regular file."
                    );
                }
                restrictFilePermissions(absolutePath);
            } else if (Files.getFileStore(parent).supportsFileAttributeView("posix")) {
                Files.createFile(
                    absolutePath,
                    PosixFilePermissions.asFileAttribute(EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE
                    ))
                );
            } else {
                Files.createFile(absolutePath);
            }
            if (!Files.isRegularFile(absolutePath, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException(
                    "The local credential vault path is not a regular file."
                );
            }
            return absolutePath;
        } catch (IOException exception) {
            throw new IllegalStateException(
                "The local credential vault directory could not be prepared."
            );
        }
    }

    private DataSource createDataSource(Path absolutePath) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.sqlite.JDBC");
        dataSource.setUrl("jdbc:sqlite:" + absolutePath);
        return dataSource;
    }

    private void initializeSchema(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            int applicationId = pragmaInt(statement, "application_id");
            int schemaVersion = pragmaInt(statement, "user_version");
            if (applicationId != 0 && applicationId != APPLICATION_ID) {
                throw new IllegalStateException(
                    "The configured SQLite file belongs to another application."
                );
            }
            if (schemaVersion > SCHEMA_VERSION) {
                throw new IllegalStateException(
                    "The local credential vault database version is not supported."
                );
            }
            if (applicationId == 0 && hasUserTables(statement)) {
                throw new IllegalStateException(
                    "Refusing to initialize the credential vault in a non-empty SQLite database."
                );
            }
            connection.setAutoCommit(false);
            statement.execute("""
                CREATE TABLE IF NOT EXISTS broker_credentials (
                    owner_id TEXT NOT NULL,
                    broker_id TEXT NOT NULL,
                    nonce BLOB NOT NULL CHECK (length(nonce) = 12),
                    ciphertext BLOB NOT NULL,
                    expires_at INTEGER,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (owner_id, broker_id)
                )
                """);
            statement.execute("PRAGMA application_id = " + APPLICATION_ID);
            statement.execute("PRAGMA user_version = " + SCHEMA_VERSION);
            connection.commit();
        } catch (SQLException exception) {
            throw new IllegalStateException(
                "The isolated local credential vault database could not be initialized."
            );
        }
    }

    private void verifyStoredCredentialRecords() {
        jdbc.query(
            """
                SELECT owner_id, broker_id, nonce, ciphertext, expires_at
                FROM broker_credentials
                """,
            result -> {
                long expiryMillis = result.getLong("expires_at");
                if (result.wasNull()) {
                    expiryMillis = -1L;
                }
                try (BrokerSecret ignored = cipher.decrypt(
                    result.getString("owner_id"),
                    result.getString("broker_id"),
                    result.getBytes("nonce"),
                    result.getBytes("ciphertext"),
                    expiryMillis
                )) {
                    // Authentication at startup prevents an incorrect key from appearing usable.
                }
            }
        );
    }

    private int pragmaInt(Statement statement, String pragma) throws SQLException {
        try (ResultSet result = statement.executeQuery("PRAGMA " + pragma)) {
            if (!result.next()) {
                throw new SQLException("SQLite pragma returned no value.");
            }
            return result.getInt(1);
        }
    }

    private boolean hasUserTables(Statement statement) throws SQLException {
        try (ResultSet result = statement.executeQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' "
                + "AND name NOT LIKE 'sqlite_%' LIMIT 1"
        )) {
            return result.next();
        }
    }

    private void restrictFilePermissions(Path absolutePath) {
        try {
            if (!Files.getFileStore(absolutePath).supportsFileAttributeView("posix")) {
                return;
            }
            Set<PosixFilePermission> filePermissions = EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE
            );
            Files.setPosixFilePermissions(absolutePath, filePermissions);
        } catch (IOException | UnsupportedOperationException exception) {
            throw new IllegalStateException(
                "The local credential vault file permissions could not be restricted."
            );
        }
    }

    private void validateScope(VerifiedOwnerScope owner, String credentialId) {
        if (owner == null || owner.value().length() > 1024
            || credentialId == null || !credentialId.matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new IllegalArgumentException("A verified owner and credential namespace are required.");
        }
    }

    private record StoredCredential(
        byte[] nonce,
        byte[] ciphertext,
        long expiryMillis,
        boolean expiryNull
    ) {
    }
}
