package com.investiq.equities.service;

import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class EquityReadSourceProperties {
    private final String source;

    public EquityReadSourceProperties(
        @Value("${investiq.equities.read-source:legacy}") String source
    ) {
        String normalized = source == null ? "" : source.trim().toLowerCase(Locale.ROOT);
        if (!"legacy".equals(normalized) && !"investiq".equals(normalized)) {
            throw new IllegalArgumentException(
                "investiq.equities.read-source must be 'legacy' or 'investiq'."
            );
        }
        this.source = normalized;
    }

    public String source() {
        return source;
    }

    public boolean isInvestiq() {
        return "investiq".equals(source);
    }
}
