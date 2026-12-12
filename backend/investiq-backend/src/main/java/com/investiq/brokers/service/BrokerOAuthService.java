package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerAuthMethod;
import com.investiq.brokers.model.BrokerConnectionInitiation;
import com.investiq.brokers.model.BrokerConnectionStatus;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult;
import com.investiq.brokers.model.BrokerOAuthCallbackResult.CallbackStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class BrokerOAuthService {
    private static final Duration STATE_TTL = Duration.ofMinutes(5);
    private final BrokerOAuthStateRepository states;
    private final Clock clock;
    private final SecureRandom secureRandom;

    @Autowired
    public BrokerOAuthService(BrokerOAuthStateRepository states) {
        this(states, Clock.systemUTC(), new SecureRandom());
    }

    public BrokerOAuthService(
        BrokerOAuthStateRepository states,
        Clock clock,
        SecureRandom secureRandom
    ) {
        this.states = states;
        this.clock = clock;
        this.secureRandom = secureRandom;
    }

    public BrokerConnectionInitiation initiate(BrokerId broker, String ownerId) {
        BrokerAuthMethod method = authMethod(broker);
        if (method == BrokerAuthMethod.ANGEL_ONE_CREDENTIAL_TOTP
            || method == BrokerAuthMethod.CUSTOM_OPERATOR_CONFIG) {
            return new BrokerConnectionInitiation(
                broker,
                BrokerConnectionStatus.NOT_CONFIGURED,
                method,
                null,
                null,
                "Credential-based authentication is not enabled in this environment."
            );
        }

        byte[] random = new byte[32];
        secureRandom.nextBytes(random);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant now = clock.instant();
        states.save(
            digest(state),
            new BrokerOAuthStateRepository.PendingOAuthState(
                ownerId,
                broker,
                now.plus(STATE_TTL)
            ),
            now
        );
        return new BrokerConnectionInitiation(
            broker,
            BrokerConnectionStatus.CONNECTING,
            method,
            state,
            "/api/v1/brokers/" + broker.name() + "/oauth/callback",
            "Authorization exchange remains disabled until a provider client is configured."
        );
    }

    public BrokerOAuthCallbackResult complete(
        BrokerId broker,
        String ownerId,
        String state,
        String code,
        String providerError
    ) {
        if (state == null || state.isBlank() || state.length() > 256
            || authMethod(broker) == BrokerAuthMethod.ANGEL_ONE_CREDENTIAL_TOTP
            || authMethod(broker) == BrokerAuthMethod.CUSTOM_OPERATOR_CONFIG) {
            return new BrokerOAuthCallbackResult(broker, CallbackStatus.INVALID_STATE);
        }
        var stored = states.consume(digest(state), ownerId, broker, clock.instant());
        if (stored.isEmpty()) {
            return new BrokerOAuthCallbackResult(broker, CallbackStatus.INVALID_STATE);
        }
        if (providerError != null && !providerError.isBlank()
            || code == null || code.isBlank() || code.length() > 4096) {
            return new BrokerOAuthCallbackResult(broker, CallbackStatus.REJECTED);
        }
        return new BrokerOAuthCallbackResult(
            broker,
            CallbackStatus.ACCEPTED_EXCHANGE_DEFERRED
        );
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
