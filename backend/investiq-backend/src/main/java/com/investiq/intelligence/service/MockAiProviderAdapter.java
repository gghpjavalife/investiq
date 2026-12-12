package com.investiq.intelligence.service;

import com.investiq.intelligence.dto.AiProviderRequest;
import com.investiq.intelligence.dto.AiProviderResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class MockAiProviderAdapter implements AiProviderAdapter {
    private static final String PROVIDER = "Python parity fixture";
    private static final String MODEL = "fixture-v1";

    @Override
    public AiProviderResponse analyze(AiProviderRequest request) {
        try (var input = new ClassPathResource(
            "intelligence/python-ai-response-fixture.json"
        ).getInputStream()) {
            return new AiProviderResponse(
                PROVIDER,
                MODEL,
                new String(input.readAllBytes(), StandardCharsets.UTF_8)
            );
        } catch (IOException exception) {
            throw new IllegalStateException("AI parity fixture is unavailable.", exception);
        }
    }
}
