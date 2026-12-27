package com.investiq.marketdata.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

public final class MarketDataContentHash {
    private MarketDataContentHash() { }

    public static String sha256(JsonNode payload, ObjectMapper objectMapper) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(canonical(payload, objectMapper).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalStateException(
                "Could not calculate the source content hash.",
                exception
            );
        }
    }

    private static String canonical(JsonNode node, ObjectMapper objectMapper)
        throws JsonProcessingException {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            node.fields().forEachRemaining(entry -> sorted.put(entry.getKey(), entry.getValue()));
            StringBuilder output = new StringBuilder("{");
            for (Map.Entry<String, JsonNode> entry : sorted.entrySet()) {
                if (output.length() > 1) {
                    output.append(',');
                }
                output.append(objectMapper.writeValueAsString(entry.getKey()))
                    .append(':')
                    .append(canonical(entry.getValue(), objectMapper));
            }
            return output.append('}').toString();
        }
        if (node.isArray()) {
            StringBuilder output = new StringBuilder("[");
            for (JsonNode child : node) {
                if (output.length() > 1) {
                    output.append(',');
                }
                output.append(canonical(child, objectMapper));
            }
            return output.append(']').toString();
        }
        return node.toString();
    }
}
