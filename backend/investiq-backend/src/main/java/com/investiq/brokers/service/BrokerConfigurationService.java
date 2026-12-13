package com.investiq.brokers.service;

import com.investiq.brokers.exception.BrokerConfigurationValidationException;
import com.investiq.brokers.model.BrokerCallbackConfiguration;
import com.investiq.brokers.model.BrokerConfigurationRequest;
import com.investiq.brokers.model.BrokerConfigurationStatus;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.VerifiedOwnerScope;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class BrokerConfigurationService {
    private static final List<BrokerId> CONFIGURABLE_BROKERS = List.of(
        BrokerId.UPSTOX,
        BrokerId.ZERODHA,
        BrokerId.ANGEL_ONE,
        BrokerId.DHAN
    );
    private static final Map<BrokerId, Set<String>> REQUIRED_FIELDS = Map.of(
        BrokerId.UPSTOX, Set.of("api_key", "api_secret"),
        BrokerId.ZERODHA, Set.of("api_key", "api_secret"),
        BrokerId.ANGEL_ONE, Set.of("api_key", "client_id", "password", "totp_secret"),
        BrokerId.DHAN, Set.of("client_id", "api_key", "api_secret")
    );

    private final Supplier<BrokerCredentialVault> vaultSupplier;
    private final BrokerOAuthProperties oauthProperties;

    @Autowired
    public BrokerConfigurationService(
        ObjectProvider<BrokerCredentialVault> vault,
        BrokerOAuthProperties oauthProperties
    ) {
        this(vault::getIfAvailable, oauthProperties);
    }

    BrokerConfigurationService(Supplier<BrokerCredentialVault> vaultSupplier) {
        this(vaultSupplier, new BrokerOAuthProperties());
    }

    BrokerConfigurationService(
        Supplier<BrokerCredentialVault> vaultSupplier,
        BrokerOAuthProperties oauthProperties
    ) {
        this.vaultSupplier = vaultSupplier;
        this.oauthProperties = oauthProperties;
    }

    public List<BrokerConfigurationStatus> statuses(VerifiedOwnerScope owner) {
        return CONFIGURABLE_BROKERS.stream().map(broker -> status(owner, broker)).toList();
    }

    public BrokerConfigurationStatus status(VerifiedOwnerScope owner, BrokerId broker) {
        if (!REQUIRED_FIELDS.containsKey(broker)) {
            return status(
                broker,
                false,
                false,
                "This broker has no user-managed configuration."
            );
        }
        BrokerCredentialVault vault = vaultSupplier.get();
        if (!isLocalOwner(owner)) {
            return status(
                broker,
                false,
                false,
                "Sensitive broker configuration is available only in local mode."
            );
        }
        if (vault == null) {
            return status(
                broker,
                false,
                false,
                "Enable the encrypted local vault to manage broker configuration."
            );
        }
        boolean configured = hasRequiredFields(vault, owner, broker);
        return status(
            broker,
            configured,
            true,
            configured
                ? "Broker configuration is encrypted in the local vault."
                : "No broker configuration is saved in User Settings."
        );
    }

    public BrokerConfigurationStatus save(
        VerifiedOwnerScope owner,
        BrokerId broker,
        BrokerConfigurationRequest request
    ) {
        requireLocalOwner(owner);
        if (request == null || !request.consentToStoreCredentials()) {
            throw new BrokerConfigurationValidationException(
                "Explicit consent is required before storing broker configuration."
            );
        }
        BrokerCredentialVault vault = requireVault();
        Map<String, String> values = validate(broker, request.credentials());
        Map<String, char[]> credentials = new LinkedHashMap<>();
        values.forEach((name, value) ->
            credentials.put(configField(name), value.toCharArray())
        );
        try (BrokerSecret secret = new BrokerSecret(credentials, null)) {
            vault.store(owner, broker, secret);
        } finally {
            credentials.values().forEach(value -> Arrays.fill(value, '\0'));
        }
        return status(owner, broker);
    }

    public BrokerConfigurationStatus remove(VerifiedOwnerScope owner, BrokerId broker) {
        requireLocalOwner(owner);
        if (!REQUIRED_FIELDS.containsKey(broker)) {
            throw new BrokerConfigurationValidationException(
                "This broker has no user-managed configuration."
            );
        }
        requireVault().delete(owner, broker);
        return status(owner, broker);
    }

    public List<BrokerConfigurationStatus> withdrawConsent(VerifiedOwnerScope owner) {
        requireLocalOwner(owner);
        BrokerCredentialVault vault = requireVault();
        for (BrokerId broker : CONFIGURABLE_BROKERS) {
            vault.delete(owner, broker);
        }
        vault.deleteByPrefix(owner, "AI_PROVIDER:");
        vault.delete(owner, "USER_PROFILE");
        return statuses(owner);
    }

    public boolean isConfigured(VerifiedOwnerScope owner, BrokerId broker) {
        return status(owner, broker).configured();
    }

    static Set<String> requiredFields(BrokerId broker) {
        Set<String> fields = REQUIRED_FIELDS.get(broker);
        if (fields == null) {
            throw new BrokerConfigurationValidationException(
                "This broker has no user-managed configuration."
            );
        }
        return fields;
    }

    static String configField(String name) {
        return "config." + name;
    }

    private BrokerConfigurationStatus status(
        BrokerId broker,
        boolean configured,
        boolean credentialStorageAvailable,
        String message
    ) {
        BrokerCallbackConfiguration callback = oauthProperties.callbackConfiguration(broker);
        return new BrokerConfigurationStatus(
            broker,
            configured,
            credentialStorageAvailable,
            message,
            callback.status(),
            callback.url()
        );
    }

    private boolean hasRequiredFields(
        BrokerCredentialVault vault,
        VerifiedOwnerScope owner,
        BrokerId broker
    ) {
        try (BrokerSecret secret = vault.load(owner, broker).orElse(null)) {
            return secret != null && REQUIRED_FIELDS.get(broker).stream()
                .allMatch(field -> secret.credentialNames().contains(configField(field)));
        }
    }

    private Map<String, String> validate(BrokerId broker, Map<String, String> input) {
        Set<String> required = requiredFields(broker);
        if (input == null || !input.keySet().equals(required)) {
            throw new BrokerConfigurationValidationException(
                "Enter all required fields for this broker and remove unsupported fields."
            );
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String field : required) {
            String value = input.get(field);
            if (value == null || value.isBlank() || value.length() > 16_384
                || value.chars().anyMatch(Character::isISOControl)) {
                throw new BrokerConfigurationValidationException(
                    "A required broker configuration field is invalid."
                );
            }
            values.put(field, value.strip());
        }
        return values;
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

    private void requireLocalOwner(VerifiedOwnerScope owner) {
        if (!isLocalOwner(owner)) {
            throw new AccessDeniedException(
                "Sensitive broker configuration is available only in local mode."
            );
        }
    }

    private boolean isLocalOwner(VerifiedOwnerScope owner) {
        return owner != null && "local".equals(owner.value());
    }
}
