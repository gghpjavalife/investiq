package com.investiq.marketdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class LegacyInstrumentIdentityMappingTests {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void verifiesEncodedKeyAndInstrumentMetadataBeforeCreatingAlias() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);

        var mapping = LegacyInstrumentIdentityMapping.verified(
            objectMapper,
            legacyKey,
            "LEGACY_GGHP",
            "SYNTHETIC",
            "NSE",
            "XNSE",
            "SYNTHETIC",
            "INE000SYN0001",
            "{\"legacy_gghp\":\"" + canonicalKey + "\"}",
            canonicalKey,
            "UPSTOX",
            " synthetic ",
            " nse ",
            "xnse",
            "SYNTHETIC",
            "INE000SYN0001"
        );

        assertThat(mapping).isPresent();
        assertThat(mapping.orElseThrow().canonicalInstrumentKey()).isEqualTo(canonicalKey);
    }

    @Test
    void rejectsUnverifiedKeyOrIdentityMetadata() {
        String canonicalKey = "NSE_EQ|INE000SYN0001";
        String legacyKey = legacyKey(canonicalKey);

        assertThat(verify(legacyKey, canonicalKey, "INE000OTHER0001",
            "SYNTHETIC", "SYNTHETIC", "NSE", "NSE", "XNSE", "XNSE"))
            .isEmpty();
        assertThat(verify(legacyKey, canonicalKey, canonicalKey,
            "SYNTHETIC", "OTHER", "NSE", "NSE", "XNSE", "XNSE"))
            .isEmpty();
        assertThat(verify(legacyKey, canonicalKey, canonicalKey,
            "SYNTHETIC", "SYNTHETIC", "NSE", "NSE", "XNSE", "XBOM"))
            .isEmpty();
    }

    private java.util.Optional<LegacyInstrumentIdentityMapping> verify(
        String legacyKey,
        String providerKey,
        String canonicalKey,
        String legacyTicker,
        String canonicalTicker,
        String legacyExchange,
        String canonicalExchange,
        String legacyMic,
        String canonicalMic
    ) {
        return LegacyInstrumentIdentityMapping.verified(
            objectMapper,
            legacyKey,
            "LEGACY_GGHP",
            legacyTicker,
            legacyExchange,
            legacyMic,
            legacyTicker,
            null,
            "{\"legacy_gghp\":\"" + providerKey + "\"}",
            canonicalKey,
            "UPSTOX",
            canonicalTicker,
            canonicalExchange,
            canonicalMic,
            canonicalTicker,
            null
        );
    }

    private String legacyKey(String canonicalKey) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
            canonicalKey.getBytes(StandardCharsets.UTF_8)
        );
        return "XNSE|LEGACY_GGHP:" + encoded;
    }
}
