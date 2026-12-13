package com.investiq.intelligence.service;

import com.investiq.brokers.service.BrokerCredentialVault;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.brokers.service.CredentialVaultException;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class VaultAiCredentialProvider implements AiCredentialProvider {
    private static final String CREDENTIAL_PREFIX = "AI_PROVIDER:";
    private final Supplier<BrokerCredentialVault> vaultSupplier;
    private final Clock clock;

    @Autowired
    public VaultAiCredentialProvider(ObjectProvider<BrokerCredentialVault> vault) {
        this(vault::getIfAvailable, Clock.systemUTC());
    }

    VaultAiCredentialProvider(
        Supplier<BrokerCredentialVault> vaultSupplier,
        Clock clock
    ) {
        this.vaultSupplier = vaultSupplier;
        this.clock = clock;
    }

    @Override
    public Optional<AiCredential> resolve(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId
    ) {
        requireLocalOwner(owner);
        BrokerCredentialVault vault = requireVault();
        try (BrokerSecret secret = vault.load(owner, credentialId(configurationId)).orElse(null)) {
            if (secret == null) {
                return Optional.empty();
            }
            if (!storedProviderMatches(secret, providerId)) {
                return Optional.empty();
            }
            char[] apiKey = secret.credential("api_key");
            if (apiKey == null || apiKey.length == 0) {
                if (apiKey != null) {
                    Arrays.fill(apiKey, '\0');
                }
                return Optional.empty();
            }
            return Optional.of(new StoredAiCredential(apiKey));
        }
    }

    @Override
    public CredentialStatus status(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId
    ) {
        requireLocalOwner(owner);
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return new CredentialStatus(false, false, false, null);
        }
        BrokerCredentialVault.CredentialMetadata metadata =
            vault.metadata(owner, credentialId(configurationId));
        boolean expired = metadata.expiresAt() != null
            && !metadata.expiresAt().isAfter(clock.instant());
        if (!metadata.present() || expired) {
            return new CredentialStatus(false, true, expired, metadata.expiresAt());
        }
        try (BrokerSecret secret = vault.load(owner, credentialId(configurationId)).orElse(null)) {
            if (!storedProviderMatches(secret, providerId)) {
                return new CredentialStatus(false, true, false, null);
            }
        }
        return new CredentialStatus(true, true, false, metadata.expiresAt());
    }

    @Override
    public boolean storageAvailable() {
        return vaultSupplier.get() != null;
    }

    @Override
    public void store(
        VerifiedOwnerScope owner,
        String configurationId,
        String providerId,
        char[] apiKey,
        boolean consent
    ) {
        requireLocalOwner(owner);
        if (!consent) {
            throw new AiConfigurationValidationException(
                "Explicit consent is required before storing an AI provider key."
            );
        }
        if (apiKey == null || apiKey.length == 0 || apiKey.length > 16_384
            || containsControlCharacter(apiKey)) {
            throw new AiConfigurationValidationException("The AI provider key is invalid.");
        }
        validateProvider(providerId);
        Map<String, char[]> credentials = new LinkedHashMap<>();
        credentials.put("api_key", apiKey);
        credentials.put("provider_id", providerId.toCharArray());
        try (BrokerSecret secret = new BrokerSecret(credentials, null)) {
            requireVault().store(owner, credentialId(configurationId), secret);
        } finally {
            credentials.values().forEach(value -> Arrays.fill(value, '\0'));
        }
    }

    @Override
    public void delete(VerifiedOwnerScope owner, String configurationId) {
        requireLocalOwner(owner);
        requireVault().delete(owner, credentialId(configurationId));
    }

    @Override
    public void deleteAll(VerifiedOwnerScope owner) {
        requireLocalOwner(owner);
        requireVault().deleteByPrefix(owner, CREDENTIAL_PREFIX);
    }

    private BrokerCredentialVault requireVault() {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            throw new CredentialVaultException(
                "The encrypted local credential vault is unavailable."
            );
        }
        return vault;
    }

    private String credentialId(String configurationId) {
        if (configurationId == null
            || !configurationId.matches(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-"
                    + "[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}"
            )) {
            throw new AiConfigurationValidationException(
                "The AI provider configuration identifier is invalid."
            );
        }
        return CREDENTIAL_PREFIX + configurationId.toLowerCase(java.util.Locale.ROOT);
    }

    private void requireLocalOwner(VerifiedOwnerScope owner) {
        if (owner == null || !"local".equals(owner.value())) {
            throw new AccessDeniedException(
                "Sensitive AI provider credentials are available only in local mode."
            );
        }
    }

    private boolean containsControlCharacter(char[] value) {
        for (char character : value) {
            if (Character.isISOControl(character)) {
                return true;
            }
        }
        return false;
    }

    private boolean storedProviderMatches(BrokerSecret secret, String providerId) {
        if (secret == null || !isValidProvider(providerId)) {
            return false;
        }
        char[] storedProvider = secret.credential("provider_id");
        if (storedProvider == null) {
            return false;
        }
        try {
            return providerId.contentEquals(java.nio.CharBuffer.wrap(storedProvider));
        } finally {
            Arrays.fill(storedProvider, '\0');
        }
    }

    private void validateProvider(String providerId) {
        if (!isValidProvider(providerId)) {
            throw new AiConfigurationValidationException("The AI provider is unsupported.");
        }
    }

    private boolean isValidProvider(String providerId) {
        return providerId != null && java.util.Set.of(
            "GEMINI",
            "OPENAI",
            "ANTHROPIC",
            "GROQ",
            "TOGETHER_AI",
            "MISTRAL",
            "DEEPSEEK",
            "OPENROUTER",
            "XAI",
            "CEREBRAS",
            "CUSTOM_OPENAI_COMPATIBLE"
        ).contains(providerId);
    }

    private static final class StoredAiCredential implements AiCredential {
        private final char[] value;
        private boolean closed;

        private StoredAiCredential(char[] value) {
            this.value = value.clone();
            Arrays.fill(value, '\0');
        }

        @Override
        public char[] value() {
            if (closed) {
                throw new IllegalStateException("Credential material is no longer available.");
            }
            return value.clone();
        }

        @Override
        public void close() {
            if (!closed) {
                Arrays.fill(value, '\0');
                closed = true;
            }
        }
    }
}
