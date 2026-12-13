package com.investiq.settings.service;

import com.investiq.brokers.service.BrokerCredentialVault;
import com.investiq.brokers.service.BrokerCredentialVault.BrokerSecret;
import com.investiq.brokers.service.CredentialVaultException;
import com.investiq.security.VerifiedOwnerScope;
import com.investiq.settings.exception.UserProfileSettingsValidationException;
import com.investiq.settings.model.UserProfileSettingsRequest;
import com.investiq.settings.model.UserProfileSettingsResponse;
import com.investiq.settings.model.UserProfileSettingsStatus;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class UserProfileSettingsService {
    private static final String CREDENTIAL_ID = "USER_PROFILE";
    private static final String DEFAULT_PHONE_COUNTRY = "India";
    private static final Set<String> PHONE_COUNTRIES = Set.of(
        "India", "United States", "Canada", "United Kingdom", "Australia",
        "New Zealand", "Singapore", "United Arab Emirates", "Saudi Arabia",
        "Qatar", "Kuwait", "Oman", "Bahrain", "South Africa", "Nigeria",
        "Kenya", "Pakistan", "Bangladesh", "Sri Lanka", "Nepal", "Philippines",
        "Malaysia", "Indonesia", "Thailand", "Vietnam", "Japan", "South Korea",
        "China", "Hong Kong", "Taiwan", "Germany", "France", "Italy", "Spain",
        "Netherlands", "Belgium", "Switzerland", "Sweden", "Norway", "Denmark",
        "Finland", "Ireland", "Poland", "Portugal", "Greece", "Turkey",
        "Ukraine", "Brazil", "Mexico", "Argentina", "Chile", "Colombia", "Peru"
    );
    private static final String EMAIL_PATTERN =
        "[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@"
            + "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
            + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+";

    private final Supplier<BrokerCredentialVault> vaultSupplier;

    @Autowired
    public UserProfileSettingsService(ObjectProvider<BrokerCredentialVault> vault) {
        this(vault::getIfAvailable);
    }

    UserProfileSettingsService(Supplier<BrokerCredentialVault> vaultSupplier) {
        this.vaultSupplier = vaultSupplier;
    }

    public UserProfileSettingsResponse load(VerifiedOwnerScope owner) {
        BrokerCredentialVault vault = vaultSupplier.get();
        boolean available = isLocalOwner(owner) && vault != null;
        if (!available) {
            return emptyResponse(false, false);
        }
        try (BrokerSecret secret = vault.load(owner, CREDENTIAL_ID).orElse(null)) {
            if (secret == null) {
                return emptyResponse(true, false);
            }
            return new UserProfileSettingsResponse(
                credentialValue(secret, "name"),
                credentialValue(secret, "email"),
                valueOrDefault(credentialValue(secret, "phone_country")),
                credentialValue(secret, "phone_national_number"),
                true,
                true
            );
        }
    }

    public UserProfileSettingsStatus save(
        VerifiedOwnerScope owner,
        UserProfileSettingsRequest request
    ) {
        if (request == null || owner == null
            || !owner.value().equals(request.expectedStorageScope())) {
            throw new AccessDeniedException(
                "The authenticated profile scope changed before settings were saved."
            );
        }
        Profile profile = validate(request);
        BrokerCredentialVault vault = vaultSupplier.get();
        boolean available = isLocalOwner(owner) && vault != null;
        if (!request.consentToStoreSensitiveSettings()) {
            if (available) {
                vault.delete(owner, CREDENTIAL_ID);
            }
            return new UserProfileSettingsStatus(available, false);
        }
        requireLocalOwner(owner);
        if (vault == null) {
            throw new CredentialVaultException(
                "The encrypted local credential vault is unavailable."
            );
        }

        Map<String, char[]> fields = new LinkedHashMap<>();
        putIfPresent(fields, "name", profile.name());
        putIfPresent(fields, "email", profile.email());
        putIfPresent(fields, "phone_national_number", profile.phoneNationalNumber());
        fields.put("phone_country", profile.phoneCountry().toCharArray());
        try (BrokerSecret secret = new BrokerSecret(fields, null)) {
            vault.store(owner, CREDENTIAL_ID, secret);
        } finally {
            fields.values().forEach(value -> Arrays.fill(value, '\0'));
        }
        return new UserProfileSettingsStatus(true, true);
    }

    private Profile validate(UserProfileSettingsRequest request) {
        if (request == null) {
            throw new UserProfileSettingsValidationException(
                "Profile settings are required."
            );
        }
        String name = normalize(request.name());
        String email = normalize(request.email());
        String country = normalize(request.phoneCountry());
        String phone = normalize(request.phoneNationalNumber());
        if (name.length() > 200 || containsControlCharacter(name)) {
            throw new UserProfileSettingsValidationException(
                "Enter a valid name or leave it blank."
            );
        }
        if (!email.isEmpty() && !isValidEmail(email)) {
            throw new UserProfileSettingsValidationException(
                "Enter a valid email address or leave it blank."
            );
        }
        if (!PHONE_COUNTRIES.contains(country)) {
            throw new UserProfileSettingsValidationException(
                "Choose a country from the phone country-code list."
            );
        }
        if (!phone.isEmpty() && !phone.matches("\\d{10}")) {
            throw new UserProfileSettingsValidationException(
                "Enter exactly 10 digits after the selected country code."
            );
        }
        return new Profile(name, email, country, phone);
    }

    private boolean isValidEmail(String email) {
        if (email.length() > 254 || !email.matches(EMAIL_PATTERN)) {
            return false;
        }
        String localPart = email.substring(0, email.indexOf('@'));
        return localPart.length() <= 64
            && !localPart.startsWith(".")
            && !localPart.endsWith(".")
            && !localPart.contains("..");
    }

    private boolean containsControlCharacter(String value) {
        return value.chars().anyMatch(Character::isISOControl);
    }

    private void putIfPresent(Map<String, char[]> fields, String name, String value) {
        if (!value.isEmpty()) {
            fields.put(name, value.toCharArray());
        }
    }

    private String credentialValue(BrokerSecret secret, String name) {
        char[] value = secret.credential(name);
        if (value == null) {
            return "";
        }
        try {
            return new String(value);
        } finally {
            Arrays.fill(value, '\0');
        }
    }

    private String valueOrDefault(String value) {
        return value.isEmpty() ? DEFAULT_PHONE_COUNTRY : value;
    }

    private UserProfileSettingsResponse emptyResponse(
        boolean available,
        boolean stored
    ) {
        return new UserProfileSettingsResponse(
            "",
            "",
            DEFAULT_PHONE_COUNTRY,
            "",
            available,
            stored
        );
    }

    private String normalize(String value) {
        return value == null ? "" : value.strip();
    }

    private void requireLocalOwner(VerifiedOwnerScope owner) {
        if (!isLocalOwner(owner)) {
            throw new AccessDeniedException(
                "Encrypted profile settings are available only in local mode."
            );
        }
    }

    private boolean isLocalOwner(VerifiedOwnerScope owner) {
        return owner != null && "local".equals(owner.value());
    }

    private record Profile(
        String name,
        String email,
        String phoneCountry,
        String phoneNationalNumber
    ) {
    }
}
