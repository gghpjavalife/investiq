package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerAuthMethod;
import com.investiq.brokers.model.BrokerConnectionInitiation;
import com.investiq.brokers.model.BrokerConnectionStatus;
import com.investiq.brokers.model.BrokerConnectionStatusInfo;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult;
import com.investiq.brokers.model.BrokerOAuthCallbackResult.CallbackStatus;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.brokers.service.BrokerCredentialVault.CredentialMetadata;
import com.investiq.brokers.service.BrokerOAuthProviderClient.TokenSet;
import com.investiq.security.VerifiedOwnerScope;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class BrokerOAuthService {
    private static final Duration STATE_TTL = Duration.ofMinutes(5);
    private final BrokerOAuthStateRepository states;
    private final BrokerOAuthProviderClient providers;
    private final Supplier<BrokerCredentialVault> vaultSupplier;
    private final Clock clock;
    private final SecureRandom secureRandom;

    @Autowired
    public BrokerOAuthService(
        BrokerOAuthStateRepository states,
        BrokerOAuthProviderClient providers,
        ObjectProvider<BrokerCredentialVault> vault
    ) {
        this(states, providers, vault::getIfAvailable, Clock.systemUTC(), new SecureRandom());
    }

    public BrokerOAuthService(
        BrokerOAuthStateRepository states,
        BrokerOAuthProviderClient providers,
        BrokerCredentialVault vault,
        Clock clock,
        SecureRandom secureRandom
    ) {
        this(states, providers, () -> vault, clock, secureRandom);
    }

    BrokerOAuthService(
        BrokerOAuthStateRepository states,
        BrokerOAuthProviderClient providers,
        Supplier<BrokerCredentialVault> vaultSupplier,
        Clock clock,
        SecureRandom secureRandom
    ) {
        this.states = states;
        this.providers = providers;
        this.vaultSupplier = vaultSupplier;
        this.clock = clock;
        this.secureRandom = secureRandom;
    }

    public BrokerConnectionInitiation initiate(
        BrokerId broker,
        VerifiedOwnerScope owner,
        boolean consentToStoreCredentials
    ) {
        if (!consentToStoreCredentials) {
            throw new IllegalArgumentException(
                "Explicit consent is required before storing broker tokens."
            );
        }
        BrokerAuthMethod method = authMethod(broker);
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return new BrokerConnectionInitiation(
                broker,
                BrokerConnectionStatus.NOT_CONFIGURED,
                method,
                null,
                "Broker authorization is not configured for this local installation."
            );
        }
        try (BrokerSecret configuration = vault.load(owner, broker).orElse(null)) {
            if (!providers.isConfigured(broker, configuration)) {
                return new BrokerConnectionInitiation(
                    broker,
                    BrokerConnectionStatus.NOT_CONFIGURED,
                    method,
                    null,
                    "Save broker app credentials in User Settings and configure the callback on this installation."
                );
            }
        }
        byte[] random = new byte[32];
        try {
            secureRandom.nextBytes(random);
            String state = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            String authorizationUrl;
            try (BrokerSecret configuration = vault.load(owner, broker).orElse(null)) {
                authorizationUrl = providers.authorizationUrl(
                    broker,
                    state,
                    configuration
                );
            }
            Instant now = clock.instant();
            states.save(
                digest(state),
                new BrokerOAuthStateRepository.PendingOAuthState(
                    owner.value(),
                    broker,
                    now.plus(STATE_TTL)
                ),
                now
            );
            return new BrokerConnectionInitiation(
                broker,
                BrokerConnectionStatus.CONNECTING,
                method,
                authorizationUrl,
                "Continue at the broker to authorize this connection."
            );
        } finally {
            Arrays.fill(random, (byte) 0);
        }
    }

    public BrokerOAuthCallbackResult complete(
        BrokerId broker,
        VerifiedOwnerScope owner,
        String state,
        String code,
        String requestToken,
        String tokenId,
        String providerError,
        String providerStatus
    ) {
        if (state == null || state.isBlank() || state.length() > 256) {
            return callbackResult(broker, CallbackStatus.INVALID_STATE,
                "This broker authorization is invalid or has expired.");
        }
        var stored = states.consume(digest(state), owner.value(), broker, clock.instant());
        if (stored.isEmpty()) {
            return callbackResult(broker, CallbackStatus.INVALID_STATE,
                "This broker authorization is invalid or has expired.");
        }
        if (providerError != null && !providerError.isBlank()
            || providerStatus != null && !providerStatus.isBlank()
                && !"success".equalsIgnoreCase(providerStatus)) {
            return callbackResult(broker, CallbackStatus.REJECTED,
                "The broker declined or cancelled authorization.");
        }
        String authorizationCode = callbackCode(broker, code, requestToken, tokenId);
        if (authorizationCode == null) {
            return callbackResult(broker, CallbackStatus.REJECTED,
                "The broker callback did not contain a valid authorization code.");
        }
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return callbackResult(broker, CallbackStatus.REJECTED,
                "The encrypted local credential vault is unavailable.");
        }
        try (BrokerSecret configuration = vault.load(owner, broker).orElse(null)) {
            if (!providers.isConfigured(broker, configuration)) {
                return callbackResult(broker, CallbackStatus.REJECTED,
                    "Broker app credentials or callback configuration are unavailable.");
            }
            try (TokenSet tokenSet = providers.exchange(
                broker,
                authorizationCode,
                configuration
            )) {
                storeTokens(vault, owner, broker, tokenSet, null, null);
                return callbackResult(broker, CallbackStatus.CONNECTED,
                    "Broker authorization completed and tokens were stored in the encrypted local vault.");
            } catch (BrokerOAuthException exception) {
                return callbackResult(broker, CallbackStatus.REJECTED, exception.getMessage());
            }
        }
    }

    public BrokerConnectionStatusInfo connectionStatus(
        VerifiedOwnerScope owner,
        BrokerId broker
    ) {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return status(broker, BrokerConnectionStatus.NOT_CONFIGURED,
                "Broker authorization or the encrypted local vault is not configured.");
        }
        CredentialMetadata metadata = vault.metadata(owner, broker);
        if (metadata.present() && metadata.expiresAt() != null
            && !metadata.expiresAt().isAfter(clock.instant())) {
            return status(broker, BrokerConnectionStatus.EXPIRED,
                "Stored broker credentials have expired; reconnect the broker.");
        }
        Optional<BrokerSecret> loaded = vault.load(owner, broker);
        try (BrokerSecret secret = loaded.orElse(null)) {
            if (!providers.isConfigured(broker, secret)) {
                return status(broker, BrokerConnectionStatus.NOT_CONFIGURED,
                    "Broker app credentials or callback configuration are not configured.");
            }
            if (secret == null || !secret.credentialNames().contains("access_token")) {
                return status(broker, BrokerConnectionStatus.DISCONNECTED,
                    "Broker is configured; connect to authorize read-only access.");
            }
            Instant accessExpiry = secretInstant(secret, "access_token_expires_at");
            if (accessExpiry == null || !accessExpiry.isAfter(clock.instant())) {
                return status(broker, BrokerConnectionStatus.EXPIRED,
                    "The broker access token has expired; reconnect or refresh the connection.");
            }
            return status(broker, BrokerConnectionStatus.CONNECTED,
                "Broker is connected; credentials remain on this device.");
        }
    }

    public BrokerConnectionStatusInfo disconnect(
        VerifiedOwnerScope owner,
        BrokerId broker
    ) {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return status(broker, BrokerConnectionStatus.NOT_CONFIGURED,
                "The encrypted local credential vault is unavailable.");
        }
        boolean remoteRevocationConfirmed = false;
        BrokerSecret secret = null;
        char[] accessToken = null;
        try {
            secret = vault.load(owner, broker).orElse(null);
            if (secret != null) {
                accessToken = secret.credential("access_token");
                if (accessToken != null) {
                    try {
                        remoteRevocationConfirmed = providers.revoke(
                            broker,
                            accessToken,
                            secret
                        );
                    } catch (IllegalArgumentException exception) {
                        remoteRevocationConfirmed = false;
                    }
                }
            }
        } catch (CredentialVaultException exception) {
            remoteRevocationConfirmed = false;
        } finally {
            if (accessToken != null) {
                Arrays.fill(accessToken, '\0');
            }
            try {
                if (secret == null) {
                    vault.delete(owner, broker);
                } else {
                    removeOAuthCredentials(vault, owner, broker, secret);
                }
            } finally {
                if (secret != null) {
                    secret.close();
                }
            }
        }
        String message = remoteRevocationConfirmed
            ? "Local credentials were removed and broker logout was confirmed."
            : "Local credentials were removed; remote broker logout is unsupported or unconfirmed.";
        return status(broker, BrokerConnectionStatus.DISCONNECTED, message);
    }

    public char[] accessToken(VerifiedOwnerScope owner, BrokerId broker) {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            throw new CredentialVaultException("The encrypted local credential vault is unavailable.");
        }
        BrokerSecret secret = vault.load(owner, broker).orElseThrow(() ->
            new CredentialVaultException("Broker credentials are missing or expired.")
        );
        try (secret) {
            char[] accessToken = secret.credential("access_token");
            Instant accessExpiry = secretInstant(secret, "access_token_expires_at");
            if (accessToken == null) {
                throw new CredentialVaultException("A broker access token is unavailable.");
            }
            if (accessExpiry == null || accessExpiry.isAfter(clock.instant().plusSeconds(30))) {
                return accessToken;
            }
            Arrays.fill(accessToken, '\0');
            char[] refreshToken = secret.credential("refresh_token");
            if (refreshToken == null) {
                throw new CredentialVaultException(
                    "The broker access token has expired; reconnect the broker."
                );
            }
            Instant refreshExpiry = secretInstant(secret, "refresh_token_expires_at");
            if (refreshExpiry != null && !refreshExpiry.isAfter(clock.instant())) {
                Arrays.fill(refreshToken, '\0');
                throw new CredentialVaultException(
                    "The broker refresh token has expired; reconnect the broker."
                );
            }
            try (TokenSet refreshed = providers.refresh(broker, refreshToken, secret)) {
                storeTokens(vault, owner, broker, refreshed, refreshToken, refreshExpiry);
                return refreshed.accessToken();
            } finally {
                Arrays.fill(refreshToken, '\0');
            }
        }
    }

    public Optional<String> cachedAccessTokenFingerprint(
        VerifiedOwnerScope owner,
        BrokerId broker
    ) {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return Optional.empty();
        }
        BrokerSecret secret = vault.load(owner, broker).orElse(null);
        if (secret == null) {
            return Optional.empty();
        }
        try (secret) {
            char[] accessToken = secret.credential("access_token");
            if (accessToken == null) {
                return Optional.empty();
            }
            try {
                Instant expiresAt = secretInstant(secret, "access_token_expires_at");
                if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
                    return Optional.empty();
                }
                return Optional.of(sha256Hex(accessToken));
            } finally {
                Arrays.fill(accessToken, '\0');
            }
        }
    }

    private String sha256Hex(char[] value) {
        ByteBuffer encoded = null;
        byte[] bytes = null;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
            bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.nio.charset.CharacterCodingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not fingerprint the cached broker token.", exception);
        } finally {
            if (bytes != null) {
                Arrays.fill(bytes, (byte) 0);
            }
            if (encoded != null && encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
        }
    }

    private void storeTokens(
        BrokerCredentialVault vault,
        VerifiedOwnerScope owner,
        BrokerId broker,
        TokenSet tokenSet,
        char[] previousRefreshToken,
        Instant previousRefreshExpiry
    ) {
        char[] accessToken = tokenSet.accessToken();
        char[] refreshToken = tokenSet.refreshToken();
        if (refreshToken == null && previousRefreshToken != null) {
            refreshToken = previousRefreshToken.clone();
        }
        Instant refreshExpiry = tokenSet.refreshExpiresAt() == null
            ? previousRefreshExpiry
            : tokenSet.refreshExpiresAt();
        Map<String, char[]> credentials = new LinkedHashMap<>();
        try (BrokerSecret existing = vault.load(owner, broker).orElse(null)) {
            if (existing != null) {
                for (String name : existing.credentialNames()) {
                    if (name.startsWith("config.")) {
                        char[] value = existing.credential(name);
                        if (value != null) {
                            credentials.put(name, value);
                        }
                    }
                }
            }
        }
        credentials.put("access_token", accessToken);
        credentials.put(
            "access_token_expires_at",
            tokenSet.accessExpiresAt().toString().toCharArray()
        );
        if (refreshToken != null) {
            credentials.put("refresh_token", refreshToken);
        }
        if (refreshExpiry != null) {
            credentials.put("refresh_token_expires_at", refreshExpiry.toString().toCharArray());
        }
        try (BrokerSecret secret = new BrokerSecret(credentials, null)) {
            vault.store(owner, broker, secret);
        } finally {
            credentials.values().forEach(value -> Arrays.fill(value, '\0'));
        }
    }

    private void removeOAuthCredentials(
        BrokerCredentialVault vault,
        VerifiedOwnerScope owner,
        BrokerId broker,
        BrokerSecret existing
    ) {
        Map<String, char[]> configuration = new LinkedHashMap<>();
        for (String name : existing.credentialNames()) {
            if (name.startsWith("config.")) {
                char[] value = existing.credential(name);
                if (value != null) {
                    configuration.put(name, value);
                }
            }
        }
        if (configuration.isEmpty()) {
            vault.delete(owner, broker);
            return;
        }
        try (BrokerSecret secret = new BrokerSecret(configuration, null)) {
            vault.store(owner, broker, secret);
        } finally {
            configuration.values().forEach(value -> Arrays.fill(value, '\0'));
        }
    }

    public boolean authorizationConfigured(VerifiedOwnerScope owner, BrokerId broker) {
        BrokerCredentialVault vault = vaultSupplier.get();
        if (vault == null) {
            return false;
        }
        try (BrokerSecret configuration = vault.load(owner, broker).orElse(null)) {
            return providers.isConfigured(broker, configuration);
        }
    }

    private Instant secretInstant(BrokerSecret secret, String field) {
        char[] value = secret.credential(field);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(new String(value));
        } catch (java.time.format.DateTimeParseException exception) {
            throw new CredentialVaultException(
                "Stored broker expiry metadata could not be verified."
            );
        } finally {
            Arrays.fill(value, '\0');
        }
    }

    private String callbackCode(
        BrokerId broker,
        String code,
        String requestToken,
        String tokenId
    ) {
        int supplied = present(code) + present(requestToken) + present(tokenId);
        if (supplied != 1) {
            return null;
        }
        String expected = switch (broker) {
            case UPSTOX -> code;
            case ZERODHA -> requestToken;
            case DHAN -> tokenId;
            case ANGEL_ONE, CUSTOM -> null;
        };
        return expected != null && expected.length() <= 4096 ? expected : null;
    }

    private int present(String value) {
        return value == null || value.isBlank() ? 0 : 1;
    }

    private BrokerOAuthCallbackResult callbackResult(
        BrokerId broker,
        CallbackStatus callbackStatus,
        String message
    ) {
        return new BrokerOAuthCallbackResult(broker, callbackStatus, message);
    }

    private BrokerConnectionStatusInfo status(
        BrokerId broker,
        BrokerConnectionStatus status,
        String message
    ) {
        return new BrokerConnectionStatusInfo(broker, status, message);
    }

    private BrokerAuthMethod authMethod(BrokerId broker) {
        return switch (broker) {
            case UPSTOX -> BrokerAuthMethod.UPSTOX_OAUTH2;
            case ZERODHA -> BrokerAuthMethod.ZERODHA_REQUEST_TOKEN;
            case DHAN -> BrokerAuthMethod.DHAN_CONSENT;
            case ANGEL_ONE -> BrokerAuthMethod.ANGEL_ONE_CREDENTIAL_TOTP;
            case CUSTOM -> BrokerAuthMethod.CUSTOM_OPERATOR_CONFIG;
        };
    }

    private String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
