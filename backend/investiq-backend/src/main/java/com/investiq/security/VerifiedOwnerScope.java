package com.investiq.security;

public final class VerifiedOwnerScope {
    private final String value;

    VerifiedOwnerScope(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("A verified owner scope is required.");
        }
        this.value = value;
    }

    public String value() {
        return value;
    }
}
