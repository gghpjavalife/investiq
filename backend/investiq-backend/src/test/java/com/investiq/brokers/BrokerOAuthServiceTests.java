package com.investiq.brokers;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerOAuthCallbackResult.CallbackStatus;
import com.investiq.brokers.service.BrokerOAuthService;
import com.investiq.brokers.service.InMemoryBrokerOAuthStateRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class BrokerOAuthServiceTests {
    @Test
    void validCallbackIsUserBoundConsumedOnceAndDoesNotExchangeCode() {
        var states = new InMemoryBrokerOAuthStateRepository();
        var service = new BrokerOAuthService(
            states,
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("UTC")),
            new SecureRandom()
        );
        var initiation = service.initiate(BrokerId.UPSTOX, "user-a");

        assertThat(initiation.state()).isNotBlank();
        assertThat(initiation.status().name()).isEqualTo("CONNECTING");
        assertThat(service.complete(
            BrokerId.UPSTOX, "user-b", initiation.state(), "auth-code", null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
        assertThat(service.complete(
            BrokerId.UPSTOX, "user-a", initiation.state(), "auth-code", null
        ).status()).isEqualTo(CallbackStatus.ACCEPTED_EXCHANGE_DEFERRED);
        assertThat(service.complete(
            BrokerId.UPSTOX, "user-a", initiation.state(), "auth-code", null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
    }

    @Test
    void providerRejectionConsumesStateWithoutExposingErrorText() {
        var service = service(new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));
        var initiation = service.initiate(BrokerId.ZERODHA, "owner");

        var result = service.complete(
            BrokerId.ZERODHA, "owner", initiation.state(), null, "access_denied"
        );

        assertThat(result.status()).isEqualTo(CallbackStatus.REJECTED);
        assertThat(service.complete(
            BrokerId.ZERODHA, "owner", initiation.state(), "code", null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
    }

    @Test
    void expiredAndMalformedStatesAreRejected() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        var service = service(clock);
        var initiation = service.initiate(BrokerId.DHAN, "owner");
        clock.advanceSeconds(301);

        assertThat(service.complete(
            BrokerId.DHAN, "owner", initiation.state(), "consent-token", null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
        assertThat(service.complete(
            BrokerId.DHAN, "owner", "not-a-state", "consent-token", null
        ).status()).isEqualTo(CallbackStatus.INVALID_STATE);
    }

    @Test
    void credentialBasedProvidersDoNotStartAnOauthFlow() {
        var service = service(new MutableClock(Instant.parse("2026-01-01T00:00:00Z")));

        var angel = service.initiate(BrokerId.ANGEL_ONE, "owner");
        var custom = service.initiate(BrokerId.CUSTOM, "owner");

        assertThat(angel.state()).isNull();
        assertThat(angel.status().name()).isEqualTo("NOT_CONFIGURED");
        assertThat(custom.state()).isNull();
        assertThat(custom.status().name()).isEqualTo("NOT_CONFIGURED");
    }

    private BrokerOAuthService service(MutableClock clock) {
        return new BrokerOAuthService(
            new InMemoryBrokerOAuthStateRepository(),
            clock,
            new SecureRandom()
        );
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
