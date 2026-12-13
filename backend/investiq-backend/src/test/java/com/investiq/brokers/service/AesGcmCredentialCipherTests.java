package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AesGcmCredentialCipherTests {
    @Test
    void encryptsAndAuthenticatesCredentialPayloadAndMetadata() {
        var cipher = new AesGcmCredentialCipher(testKey(1), new SecureRandom());
        var original = new BrokerSecret(
            Map.of(
                "access_token", "synthetic-access-token".toCharArray(),
                "api_secret", "synthetic-api-secret".toCharArray()
            ),
            Instant.parse("2026-12-13T10:00:00Z")
        );
        var encrypted = cipher.encrypt("owner-a", BrokerId.UPSTOX, original);

        assertThat(new String(encrypted.ciphertext()))
            .doesNotContain("synthetic-access-token")
            .doesNotContain("synthetic-api-secret");

        try (BrokerSecret decrypted = cipher.decrypt(
            "owner-a",
            BrokerId.UPSTOX,
            encrypted.nonce(),
            encrypted.ciphertext(),
            encrypted.expiryMillis()
        )) {
            assertThat(new String(decrypted.credential("access_token")))
                .isEqualTo("synthetic-access-token");
            assertThat(new String(decrypted.credential("api_secret")))
                .isEqualTo("synthetic-api-secret");
            assertThat(decrypted.expiresAt())
                .isEqualTo(Instant.parse("2026-12-13T10:00:00Z"));
        } finally {
            original.close();
        }
    }

    @Test
    void wrongKeyAndCiphertextTamperingAreRejected() {
        var cipher = new AesGcmCredentialCipher(testKey(2), new SecureRandom());
        BrokerSecret input = new BrokerSecret(
            Map.of("access_token", "synthetic-token".toCharArray()),
            null
        );
        var encrypted = cipher.encrypt("owner-a", BrokerId.ZERODHA, input);
        input.close();
        var wrongKey = new AesGcmCredentialCipher(testKey(3), new SecureRandom());

        assertThatThrownBy(() -> wrongKey.decrypt(
            "owner-a",
            BrokerId.ZERODHA,
            encrypted.nonce(),
            encrypted.ciphertext(),
            encrypted.expiryMillis()
        )).isInstanceOf(CredentialVaultException.class)
            .hasMessageContaining("could not be authenticated");

        byte[] modified = encrypted.ciphertext().clone();
        modified[modified.length - 1] ^= 0x01;
        assertThatThrownBy(() -> cipher.decrypt(
            "owner-a",
            BrokerId.ZERODHA,
            encrypted.nonce(),
            modified,
            encrypted.expiryMillis()
        )).isInstanceOf(CredentialVaultException.class);
        assertThatThrownBy(() -> cipher.decrypt(
            "owner-b",
            BrokerId.ZERODHA,
            encrypted.nonce(),
            encrypted.ciphertext(),
            encrypted.expiryMillis()
        )).isInstanceOf(CredentialVaultException.class);
        assertThatThrownBy(() -> cipher.decrypt(
            "owner-a",
            BrokerId.DHAN,
            encrypted.nonce(),
            encrypted.ciphertext(),
            encrypted.expiryMillis()
        )).isInstanceOf(CredentialVaultException.class);
        Arrays.fill(modified, (byte) 0);
    }

    @Test
    void missingOrInvalidKeyIsRejectedWithoutFallback() {
        assertThatThrownBy(() -> new AesGcmCredentialCipher("", new SecureRandom()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("key is missing");
        assertThatThrownBy(() -> new AesGcmCredentialCipher("not-base64", new SecureRandom()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Base64 encoded");
        assertThatThrownBy(() -> new AesGcmCredentialCipher(
            Base64.getEncoder().encodeToString(new byte[16]),
            new SecureRandom()
        )).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("32 bytes");
    }

    @Test
    void secretAccessReturnsCopiesAndCloseClearsFurtherAccess() {
        char[] source = "synthetic-token".toCharArray();
        var secret = new BrokerSecret(Map.of("access_token", source), null);
        Arrays.fill(source, '\0');

        char[] copy = secret.credential("access_token");
        assertThat(new String(copy)).isEqualTo("synthetic-token");
        Arrays.fill(copy, '\0');
        secret.close();

        assertThatThrownBy(() -> secret.credential("access_token"))
            .isInstanceOf(IllegalStateException.class);
    }

    private String testKey(int seed) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) seed);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
