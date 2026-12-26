package com.investiq.marketdata.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

public final class LegacyInstrumentIdentityMapping {
    private static final String LEGACY_SOURCE = "LEGACY_GGHP";
    private static final String CANONICAL_SOURCE = "UPSTOX";
    private static final String LEGACY_KEY_MARKER = "|LEGACY_GGHP:";

    private final String legacyInstrumentKey;
    private final String canonicalInstrumentKey;
    private final String ticker;
    private final String exchange;
    private final String mic;

    private LegacyInstrumentIdentityMapping(
        String legacyInstrumentKey,
        String canonicalInstrumentKey,
        String ticker,
        String exchange,
        String mic
    ) {
        this.legacyInstrumentKey = legacyInstrumentKey;
        this.canonicalInstrumentKey = canonicalInstrumentKey;
        this.ticker = ticker;
        this.exchange = exchange;
        this.mic = mic;
    }

    public static Optional<LegacyInstrumentIdentityMapping> verified(
        ObjectMapper objectMapper,
        String legacyInstrumentKey,
        String legacyIdentitySource,
        String legacyTicker,
        String legacyExchange,
        String legacyMic,
        String legacyTradingSymbol,
        String legacyIsin,
        String legacyProviderIdsJson,
        String canonicalInstrumentKey,
        String canonicalIdentitySource,
        String canonicalTicker,
        String canonicalExchange,
        String canonicalMic,
        String canonicalTradingSymbol,
        String canonicalIsin
    ) {
        if (!LEGACY_SOURCE.equals(legacyIdentitySource)
            || !CANONICAL_SOURCE.equals(canonicalIdentitySource)
            || !sameRequired(legacyMic, canonicalMic)
            || !sameRequired(legacyExchange, canonicalExchange)
            || !sameRequired(legacyTicker, canonicalTicker)
            || !sameWhenBothPresent(legacyTradingSymbol, canonicalTradingSymbol)
            || !sameWhenBothPresent(legacyIsin, canonicalIsin)) {
            return Optional.empty();
        }
        String decodedKey = decodeCanonicalKey(legacyInstrumentKey, legacyMic);
        if (decodedKey == null || !decodedKey.equals(canonicalInstrumentKey)) {
            return Optional.empty();
        }
        try {
            JsonNode providerIds = objectMapper.readTree(
                legacyProviderIdsJson == null ? "{}" : legacyProviderIdsJson
            );
            if (!decodedKey.equals(providerIds.path("legacy_gghp").asText(null))) {
                return Optional.empty();
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                "Stored legacy instrument provider identifiers are invalid JSON.",
                exception
            );
        }
        return Optional.of(new LegacyInstrumentIdentityMapping(
            legacyInstrumentKey,
            canonicalInstrumentKey,
            canonicalTicker.trim(),
            canonicalExchange.trim(),
            canonicalMic.trim()
        ));
    }

    public static String decodeCanonicalKey(String legacyInstrumentKey, String mic) {
        if (legacyInstrumentKey == null || mic == null || mic.isBlank()) {
            return null;
        }
        String prefix = mic.trim().toUpperCase(Locale.ROOT) + LEGACY_KEY_MARKER;
        if (!legacyInstrumentKey.regionMatches(
            true, 0, prefix, 0, prefix.length()
        )) {
            return null;
        }
        String encodedKey = legacyInstrumentKey.substring(prefix.length());
        try {
            return new String(
                Base64.getUrlDecoder().decode(encodedKey),
                StandardCharsets.UTF_8
            );
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static boolean sameRequired(String left, String right) {
        return left != null && !left.isBlank() && right != null && !right.isBlank()
            && normalize(left).equals(normalize(right));
    }

    private static boolean sameWhenBothPresent(String left, String right) {
        return left == null || left.isBlank() || right == null || right.isBlank()
            || normalize(left).equals(normalize(right));
    }

    private static String normalize(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    public String legacyInstrumentKey() {
        return legacyInstrumentKey;
    }

    public String canonicalInstrumentKey() {
        return canonicalInstrumentKey;
    }

    public String ticker() {
        return ticker;
    }

    public String exchange() {
        return exchange;
    }

    public String mic() {
        return mic;
    }
}
