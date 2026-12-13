package com.investiq.brokers.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

final class LocalBrokerCredentialVaultKeyStore {
    private static final int KEY_BYTES = 32;
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = EnumSet.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE,
        PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = EnumSet.of(
        PosixFilePermission.OWNER_READ,
        PosixFilePermission.OWNER_WRITE
    );

    private final Path keyFile;
    private final Path databaseFile;
    private final String configuredKeyBase64;
    private final SecureRandom secureRandom;

    LocalBrokerCredentialVaultKeyStore(
        Path keyFile,
        Path databaseFile,
        String configuredKeyBase64,
        SecureRandom secureRandom
    ) {
        this.keyFile = keyFile;
        this.databaseFile = databaseFile;
        this.configuredKeyBase64 = configuredKeyBase64;
        this.secureRandom = secureRandom;
    }

    String loadOrCreateKeyBase64() {
        byte[] configuredKey = decodeConfiguredKey();
        try {
            Path absoluteKeyFile = prepareKeyDirectory();
            if (Files.exists(absoluteKeyFile, LinkOption.NOFOLLOW_LINKS)) {
                return loadExistingKey(absoluteKeyFile, configuredKey);
            }
            if (configuredKey != null) {
                return Base64.getEncoder().encodeToString(configuredKey);
            }
            if (databaseFile != null
                && Files.exists(databaseFile.toAbsolutePath().normalize(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException(
                    "The local credential vault database exists but its key file is missing; "
                        + "refusing to generate a replacement key."
                );
            }
            return createKeyFile(absoluteKeyFile);
        } catch (IOException exception) {
            throw new IllegalStateException(
                "The local credential vault key file could not be secured."
            );
        } finally {
            if (configuredKey != null) {
                Arrays.fill(configuredKey, (byte) 0);
            }
        }
    }

    private byte[] decodeConfiguredKey() {
        if (configuredKeyBase64 == null || configuredKeyBase64.isBlank()) {
            return null;
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(configuredKeyBase64);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                "The local broker credential vault encryption key must be Base64 encoded."
            );
        }
        if (key.length != KEY_BYTES) {
            Arrays.fill(key, (byte) 0);
            throw new IllegalStateException(
                "The local broker credential vault encryption key must decode to 32 bytes."
            );
        }
        return key;
    }

    private Path prepareKeyDirectory() throws IOException {
        if (keyFile == null) {
            throw new IllegalStateException("A local credential vault key path is required.");
        }
        Path absoluteKeyFile = keyFile.toAbsolutePath().normalize();
        Path parent = absoluteKeyFile.getParent();
        if (parent == null || Files.isSymbolicLink(absoluteKeyFile)
            || Files.isSymbolicLink(parent)) {
            throw new IllegalStateException(
                "The local credential vault key path must be a regular local path."
            );
        }
        Files.createDirectories(parent);
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(
                "The local credential vault key directory is invalid."
            );
        }
        restrictToCurrentUser(parent, true);
        return absoluteKeyFile;
    }

    private String loadExistingKey(Path path, byte[] configuredKey) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            || Files.size(path) != KEY_BYTES) {
            throw new IllegalStateException(
                "The local credential vault key file is invalid."
            );
        }
        restrictToCurrentUser(path, false);
        byte[] storedKey = Files.readAllBytes(path);
        try {
            if (configuredKey != null && !MessageDigest.isEqual(storedKey, configuredKey)) {
                throw new IllegalStateException(
                    "The configured local credential vault key does not match its protected key file."
                );
            }
            return Base64.getEncoder().encodeToString(storedKey);
        } finally {
            Arrays.fill(storedKey, (byte) 0);
        }
    }

    private String createKeyFile(Path path) throws IOException {
        byte[] generatedKey = new byte[KEY_BYTES];
        secureRandom.nextBytes(generatedKey);
        try {
            try {
                FileStore fileStore = Files.getFileStore(path.getParent());
                if (fileStore.supportsFileAttributeView("posix")) {
                    Files.createFile(
                        path,
                        PosixFilePermissions.asFileAttribute(FILE_PERMISSIONS)
                    );
                } else {
                    Files.createFile(path);
                }
            } catch (FileAlreadyExistsException exception) {
                return loadExistingKey(path, null);
            }
            restrictToCurrentUser(path, false);
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(generatedKey);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            return Base64.getEncoder().encodeToString(generatedKey);
        } finally {
            Arrays.fill(generatedKey, (byte) 0);
        }
    }

    private void restrictToCurrentUser(Path path, boolean directory) throws IOException {
        UserPrincipal currentUser = FileSystems.getDefault()
            .getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
        if (!currentUser.equals(Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))) {
            throw new IllegalStateException(
                "The local credential vault key path is not owned by the current OS user."
            );
        }

        FileStore fileStore = Files.getFileStore(path);
        if (fileStore.supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(
                path,
                directory ? DIRECTORY_PERMISSIONS : FILE_PERMISSIONS
            );
            return;
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(
            path,
            AclFileAttributeView.class,
            LinkOption.NOFOLLOW_LINKS
        );
        if (aclView == null || !fileStore.supportsFileAttributeView("acl")) {
            throw new IOException(
                "The local file system cannot apply owner-only key permissions."
            );
        }
        aclView.setAcl(List.of(AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(currentUser)
            .setPermissions(EnumSet.allOf(AclEntryPermission.class))
            .build()));
        List<AclEntry> acl = aclView.getAcl();
        if (acl.size() != 1
            || !acl.get(0).principal().equals(currentUser)
            || acl.get(0).type() != AclEntryType.ALLOW
            || !acl.get(0).permissions().containsAll(EnumSet.allOf(AclEntryPermission.class))) {
            throw new IOException(
                "The local credential vault key ACL could not be restricted to the current user."
            );
        }
    }
}
