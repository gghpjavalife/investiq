package com.investiq.settings.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.service.BrokerCredentialVault;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import com.investiq.settings.exception.UserProfileSettingsValidationException;
import com.investiq.settings.model.UserProfileSettingsRequest;
import com.investiq.settings.model.UserProfileSettingsResponse;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class UserProfileSettingsServiceTests {
    private InMemoryCredentialVault vault;
    private UserProfileSettingsService service;
    private VerifiedOwnerScope localOwner;

    @BeforeEach
    void setUp() {
        vault = new InMemoryCredentialVault();
        service = new UserProfileSettingsService(() -> vault);
        localOwner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
    }

    @Test
    void storesAndReloadsConsentGrantedProfileThroughTheEncryptedVaultContract() {
        var saved = service.save(localOwner, new UserProfileSettingsRequest(
            "InvestIQ User",
            "person@example.com",
            "India",
            "9876543210",
            true,
            "local"
        ));

        assertThat(saved.credentialStorageAvailable()).isTrue();
        assertThat(saved.stored()).isTrue();
        assertThat(service.load(localOwner)).isEqualTo(new UserProfileSettingsResponse(
            "InvestIQ User",
            "person@example.com",
            "India",
            "9876543210",
            true,
            true
        ));
    }

    @Test
    void acceptsProfileNamesLongerThanTwoHundredCharactersLikeTheReferenceWorkflow() {
        String name = "N".repeat(201);

        service.save(localOwner, new UserProfileSettingsRequest(
            name, "", "India", "", true, "local"
        ));

        assertThat(service.load(localOwner).name()).isEqualTo(name);
    }

    @Test
    void updatesAndRemovesTheSavedProfileWhenConsentIsWithdrawn() {
        service.save(localOwner, new UserProfileSettingsRequest(
            "Old Name", "old@example.com", "India", "9876543210", true, "local"
        ));

        service.save(localOwner, new UserProfileSettingsRequest(
            "New Name", "new@example.com", "Canada", "2345678901", true, "local"
        ));
        assertThat(service.load(localOwner)).isEqualTo(new UserProfileSettingsResponse(
            "New Name",
            "new@example.com",
            "Canada",
            "2345678901",
            true,
            true
        ));

        var withdrawn = service.save(localOwner, new UserProfileSettingsRequest(
            "New Name", "new@example.com", "Canada", "2345678901", false, "local"
        ));

        assertThat(withdrawn.stored()).isFalse();
        assertThat(service.load(localOwner).stored()).isFalse();
    }

    @Test
    void validatesOptionalEmailAndTenDigitNationalPhoneBeforeSaving() {
        assertThatThrownBy(() -> service.save(localOwner, new UserProfileSettingsRequest(
            "User", "invalid-email", "India", "9876543210", true, "local"
        ))).isInstanceOf(UserProfileSettingsValidationException.class)
            .hasMessageContaining("valid email");
        assertThatThrownBy(() -> service.save(localOwner, new UserProfileSettingsRequest(
            "User", "", "India", "987654321", true, "local"
        ))).isInstanceOf(UserProfileSettingsValidationException.class)
            .hasMessageContaining("exactly 10 digits");
        assertThatThrownBy(() -> service.save(localOwner, new UserProfileSettingsRequest(
            "User", "", "Unknown", "", true, "local"
        ))).isInstanceOf(UserProfileSettingsValidationException.class)
            .hasMessageContaining("country");
        assertThat(vault.metadata(localOwner, "USER_PROFILE").present()).isFalse();
    }

    @Test
    void rejectsConsentForSharedAccountScopes() {
        var sharedOwner = new AuthenticatedOwnerResolver("oidc").resolveScope(
            new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic-token")
                    .header("alg", "RS256")
                    .issuer("https://issuer.example")
                    .subject("synthetic-owner")
                    .build(),
                AuthorityUtils.createAuthorityList("ROLE_USER"),
                "synthetic-owner"
            )
        );

        assertThatThrownBy(() -> service.save(
            sharedOwner,
            new UserProfileSettingsRequest("", "", "India", "", true, sharedOwner.value())
        )).isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("only in local mode");
        assertThat(service.load(sharedOwner).credentialStorageAvailable()).isFalse();
    }

    @Test
    void allowsOptionalEmptyContactFieldsAndPersistsTheSelectedCountry() {
        service.save(localOwner, new UserProfileSettingsRequest(
            "", "", "Canada", "", true, "local"
        ));

        assertThat(service.load(localOwner).phoneCountry()).isEqualTo("Canada");
        assertThat(service.load(localOwner).name()).isEmpty();
        assertThat(service.load(localOwner).email()).isEmpty();
    }

    @Test
    void rejectsProfileSaveWhenTheAuthenticatedScopeChanged() {
        assertThatThrownBy(() -> service.save(localOwner, new UserProfileSettingsRequest(
            "Other User",
            "",
            "India",
            "",
            true,
            "account-" + "a".repeat(64)
        ))).isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("scope changed");
        assertThat(vault.metadata(localOwner, "USER_PROFILE").present()).isFalse();
    }

    private static final class InMemoryCredentialVault implements BrokerCredentialVault {
        private final Map<String, Map<String, Map<String, char[]>>> records = new HashMap<>();

        @Override
        public Optional<BrokerSecret> load(VerifiedOwnerScope owner, String credentialId) {
            Map<String, char[]> fields = ownerRecords(owner).get(credentialId);
            return fields == null
                ? Optional.empty()
                : Optional.of(new BrokerSecret(fields, null));
        }

        @Override
        public CredentialMetadata metadata(VerifiedOwnerScope owner, String credentialId) {
            return new CredentialMetadata(
                ownerRecords(owner).containsKey(credentialId),
                (Instant) null
            );
        }

        @Override
        public void store(
            VerifiedOwnerScope owner,
            String credentialId,
            BrokerSecret secret
        ) {
            Map<String, char[]> fields = new LinkedHashMap<>();
            for (String name : secret.credentialNames()) {
                fields.put(name, secret.credential(name));
            }
            Map<String, char[]> previous = ownerRecords(owner).put(credentialId, fields);
            clear(previous);
        }

        @Override
        public void delete(VerifiedOwnerScope owner, String credentialId) {
            clear(ownerRecords(owner).remove(credentialId));
        }

        @Override
        public void deleteByPrefix(VerifiedOwnerScope owner, String credentialIdPrefix) {
            Map<String, Map<String, char[]>> records = ownerRecords(owner);
            for (String credentialId : records.keySet().toArray(String[]::new)) {
                if (credentialId.startsWith(credentialIdPrefix)) {
                    clear(records.remove(credentialId));
                }
            }
        }

        private Map<String, Map<String, char[]>> ownerRecords(VerifiedOwnerScope owner) {
            return records.computeIfAbsent(owner.value(), ignored -> new HashMap<>());
        }

        private void clear(Map<String, char[]> fields) {
            if (fields != null) {
                fields.values().forEach(value -> Arrays.fill(value, '\0'));
            }
        }
    }
}
