package com.investiq.intelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import com.investiq.brokers.service.BrokerCredentialVault;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class VaultAiCredentialProviderTests {
    private static final String CONFIGURATION_ID =
        "00000000-0000-4000-8000-000000000001";
    private static final String CREDENTIAL_ID = "AI_PROVIDER:" + CONFIGURATION_ID;
    private final BrokerCredentialVault vault = mock(BrokerCredentialVault.class);
    private final VerifiedOwnerScope owner = new AuthenticatedOwnerResolver("local")
        .resolveScope(new PreAuthenticatedAuthenticationToken(
            "local-user", "", AuthorityUtils.NO_AUTHORITIES
        ));
    private final VaultAiCredentialProvider provider = new VaultAiCredentialProvider(
        () -> vault,
        Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC)
    );

    @BeforeEach
    void setUp() {
        when(vault.metadata(owner, CREDENTIAL_ID))
            .thenReturn(new BrokerCredentialVault.CredentialMetadata(true, null));
    }

    @Test
    void resolvesOnlyTheExpectedProviderAndReturnsWipeableCredentialMaterial() {
        when(vault.load(owner, CREDENTIAL_ID)).thenAnswer(invocation ->
            Optional.of(secret("synthetic-gemini-key", "GEMINI"))
        );

        var credential = provider.resolve(owner, CONFIGURATION_ID, "GEMINI").orElseThrow();
        char[] value = credential.value();
        assertThat(new String(value)).isEqualTo("synthetic-gemini-key");
        java.util.Arrays.fill(value, '\0');
        credential.close();

        assertThatThrownBy(credential::value)
            .isInstanceOf(IllegalStateException.class);
        assertThat(provider.resolve(owner, CONFIGURATION_ID, "OPENAI")).isEmpty();
        assertThat(provider.status(owner, CONFIGURATION_ID, "OPENAI").configured()).isFalse();
    }

    @Test
    void requiresExplicitConsentAndStoresOnlyInTheExistingVault() {
        char[] key = "synthetic-openai-key".toCharArray();
        assertThatThrownBy(() ->
            provider.store(owner, CONFIGURATION_ID, "OPENAI", key.clone(), false)
        ).isInstanceOf(AiConfigurationValidationException.class)
            .hasMessageContaining("Explicit consent");

        doAnswer(invocation -> {
            BrokerSecret stored = invocation.getArgument(2);
            assertThat(new String(stored.credential("api_key")))
                .isEqualTo("synthetic-openai-key");
            assertThat(new String(stored.credential("provider_id"))).isEqualTo("OPENAI");
            return null;
        }).when(vault).store(eq(owner), eq(CREDENTIAL_ID), any(BrokerSecret.class));

        provider.store(owner, CONFIGURATION_ID, "OPENAI", key, true);

        assertThat(key).contains('\0');
        verify(vault).store(eq(owner), eq(CREDENTIAL_ID), any(BrokerSecret.class));
    }

    @Test
    void reportsExpiredMetadataWithoutReturningCredentialsAndRejectsSharedOwner() {
        when(vault.metadata(owner, CREDENTIAL_ID)).thenReturn(
            new BrokerCredentialVault.CredentialMetadata(
                true,
                Instant.parse("2026-12-13T09:59:59Z")
            )
        );
        var status = provider.status(owner, CONFIGURATION_ID, "GEMINI");
        assertThat(status.configured()).isFalse();
        assertThat(status.expired()).isTrue();
        assertThat(status.expiresAt())
            .isEqualTo(Instant.parse("2026-12-13T09:59:59Z"));

        VerifiedOwnerScope sharedOwner = new VerifiedOwnerScopeForTest().scope();
        assertThatThrownBy(() -> provider.store(
            sharedOwner,
            CONFIGURATION_ID,
            "GEMINI",
            "synthetic-key".toCharArray(),
            true
        )).isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("only in local mode");
        verify(vault, never()).store(
            any(com.investiq.security.VerifiedOwnerScope.class),
            any(String.class),
            any(BrokerSecret.class)
        );
    }

    @Test
    void deletesOnlyTheRequestedConfigurationOrAiNamespace() {
        provider.delete(owner, CONFIGURATION_ID);
        provider.deleteAll(owner);

        verify(vault).delete(owner, CREDENTIAL_ID);
        verify(vault).deleteByPrefix(owner, "AI_PROVIDER:");
    }

    private BrokerSecret secret(String key, String providerId) {
        return new BrokerSecret(Map.of(
            "api_key", key.toCharArray(),
            "provider_id", providerId.toCharArray()
        ), null);
    }

    private static final class VerifiedOwnerScopeForTest {
        private VerifiedOwnerScope scope() {
            var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic")
                .header("alg", "RS256")
                .issuer("https://issuer.example")
                .subject("test-owner")
                .build();
            return new AuthenticatedOwnerResolver("oidc").resolveScope(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                    jwt,
                    AuthorityUtils.createAuthorityList("ROLE_USER"),
                    "test-owner"
                )
            );
        }
    }
}
