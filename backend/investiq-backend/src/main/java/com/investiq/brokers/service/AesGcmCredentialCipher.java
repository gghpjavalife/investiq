package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class AesGcmCredentialCipher {
    private static final int FORMAT_VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MAX_PLAINTEXT_BYTES = 1_048_576;
    private final SecretKeySpec key;
    private final SecureRandom secureRandom;

    AesGcmCredentialCipher(String keyBase64, SecureRandom secureRandom) {
        if (keyBase64 == null || keyBase64.isBlank()) {
            throw new IllegalStateException(
                "The local broker credential vault is enabled but its encryption key is missing."
            );
        }
        byte[] keyBytes;
        try {
            keyBytes = java.util.Base64.getDecoder().decode(keyBase64);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                "The local broker credential vault encryption key must be Base64 encoded.",
                exception
            );
        }
        try {
            if (keyBytes.length != 32) {
                throw new IllegalStateException(
                    "The local broker credential vault encryption key must decode to 32 bytes."
                );
            }
            this.key = new SecretKeySpec(keyBytes, "AES");
            this.secureRandom = secureRandom;
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    EncryptedCredential encrypt(String ownerId, BrokerId broker, BrokerSecret secret) {
        if (broker == null) {
            throw new IllegalArgumentException("A credential namespace is required.");
        }
        return encrypt(ownerId, broker.name(), secret);
    }

    EncryptedCredential encrypt(String ownerId, String credentialId, BrokerSecret secret) {
        long expiryMillis = expiryMillis(secret.expiresAt());
        byte[] plaintext = null;
        try {
            plaintext = serialize(secret, expiryMillis);
            byte[] nonce = new byte[NONCE_BYTES];
            secureRandom.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(additionalData(ownerId, credentialId, expiryMillis));
            return new EncryptedCredential(nonce, cipher.doFinal(plaintext), expiryMillis);
        } catch (GeneralSecurityException | IOException exception) {
            throw new CredentialVaultException(
                "Credential encryption failed; no credential data was stored."
            );
        } finally {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    BrokerSecret decrypt(
        String ownerId,
        BrokerId broker,
        byte[] nonce,
        byte[] ciphertext,
        long expiryMillis
    ) {
        if (broker == null) {
            throw new IllegalArgumentException("A credential namespace is required.");
        }
        return decrypt(ownerId, broker.name(), nonce, ciphertext, expiryMillis);
    }

    BrokerSecret decrypt(
        String ownerId,
        String credentialId,
        byte[] nonce,
        byte[] ciphertext,
        long expiryMillis
    ) {
        byte[] plaintext = null;
        try {
            if (nonce == null || nonce.length != NONCE_BYTES
                || ciphertext == null || ciphertext.length < 16
                || ciphertext.length > MAX_PLAINTEXT_BYTES + 16) {
                throw new GeneralSecurityException("Invalid encrypted credential envelope.");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(additionalData(ownerId, credentialId, expiryMillis));
            plaintext = cipher.doFinal(ciphertext);
            return deserialize(plaintext, expiryMillis);
        } catch (GeneralSecurityException | IOException | RuntimeException exception) {
            throw new CredentialVaultException(
                "Stored credentials could not be authenticated or decrypted. Verify the vault key and database integrity."
            );
        } finally {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    private byte[] serialize(BrokerSecret secret, long expiryMillis) throws IOException {
        WipingByteArrayOutputStream bytes = new WipingByteArrayOutputStream();
        try {
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(FORMAT_VERSION);
                output.writeLong(expiryMillis);
                var names = secret.credentialNames().stream().sorted().toList();
                output.writeInt(names.size());
                for (String name : names) {
                    output.writeUTF(name);
                    char[] value = secret.credential(name);
                    if (value == null) {
                        throw new IOException("Credential material is unavailable.");
                    }
                    byte[] encoded;
                    try {
                        encoded = encode(value);
                    } finally {
                        Arrays.fill(value, '\0');
                    }
                    try {
                        if (encoded.length == 0 || encoded.length > 65_536) {
                            throw new IOException("Credential field length is invalid.");
                        }
                        output.writeInt(encoded.length);
                        output.write(encoded);
                    } finally {
                        Arrays.fill(encoded, (byte) 0);
                    }
                }
            }
            byte[] result = bytes.toByteArray();
            if (result.length > MAX_PLAINTEXT_BYTES) {
                Arrays.fill(result, (byte) 0);
                throw new IOException("Credential record exceeds the supported size.");
            }
            return result;
        } finally {
            bytes.clear();
        }
    }

    private BrokerSecret deserialize(byte[] plaintext, long expectedExpiryMillis)
        throws IOException {
        Map<String, char[]> credentials = new LinkedHashMap<>();
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(plaintext))) {
            if (input.readInt() != FORMAT_VERSION) {
                throw new IOException("Unsupported credential record version.");
            }
            long expiryMillis = input.readLong();
            if (expiryMillis != expectedExpiryMillis) {
                throw new IOException("Credential expiry metadata does not match.");
            }
            int count = input.readInt();
            if (count < 1 || count > 64) {
                throw new IOException("Credential field count is invalid.");
            }
            for (int index = 0; index < count; index++) {
                String name = input.readUTF();
                int length = input.readInt();
                if (length < 1 || length > 65_536 || length > input.available()) {
                    throw new IOException("Credential field length is invalid.");
                }
                byte[] encoded = input.readNBytes(length);
                try {
                    char[] decoded = decode(encoded);
                    if (credentials.putIfAbsent(name, decoded) != null) {
                        Arrays.fill(decoded, '\0');
                        throw new IOException("Credential field is duplicated.");
                    }
                } finally {
                    Arrays.fill(encoded, (byte) 0);
                }
            }
            if (input.available() != 0) {
                throw new IOException("Credential record contains trailing data.");
            }
            Instant expiresAt = expiryMillis < 0 ? null : Instant.ofEpochMilli(expiryMillis);
            return new BrokerSecret(credentials, expiresAt);
        } finally {
            credentials.values().forEach(value -> Arrays.fill(value, '\0'));
        }
    }

    private byte[] additionalData(String ownerId, String credentialId, long expiryMillis)
        throws IOException {
        if (ownerId == null || ownerId.isBlank() || ownerId.length() > 1024
            || credentialId == null || !credentialId.matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new IllegalArgumentException("Credential owner or namespace is invalid.");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeInt(FORMAT_VERSION);
            output.writeUTF(ownerId);
            output.writeUTF(credentialId);
            output.writeLong(expiryMillis);
        }
        return bytes.toByteArray();
    }

    private byte[] encode(char[] value) throws CharacterCodingException {
        ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value));
        byte[] result = new byte[encoded.remaining()];
        encoded.get(result);
        if (encoded.hasArray()) {
            Arrays.fill(encoded.array(), (byte) 0);
        }
        return result;
    }

    private char[] decode(byte[] value) throws CharacterCodingException {
        CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(value));
        char[] result = new char[decoded.remaining()];
        decoded.get(result);
        if (decoded.hasArray()) {
            Arrays.fill(decoded.array(), '\0');
        }
        return result;
    }

    private long expiryMillis(Instant expiresAt) {
        if (expiresAt == null) {
            return -1L;
        }
        try {
            long value = expiresAt.toEpochMilli();
            if (value < 0) {
                throw new IllegalArgumentException("Credential expiry is invalid.");
            }
            return value;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Credential expiry is out of range.", exception);
        }
    }

    record EncryptedCredential(byte[] nonce, byte[] ciphertext, long expiryMillis) {
    }

    private static final class WipingByteArrayOutputStream extends ByteArrayOutputStream {
        void clear() {
            Arrays.fill(buf, (byte) 0);
            reset();
        }
    }
}
