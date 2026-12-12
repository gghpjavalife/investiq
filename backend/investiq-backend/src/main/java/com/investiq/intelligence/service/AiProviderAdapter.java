package com.investiq.intelligence.service;

import com.investiq.intelligence.dto.AiProviderRequest;
import com.investiq.intelligence.dto.AiProviderResponse;

public interface AiProviderAdapter {
    AiProviderResponse analyze(AiProviderRequest request);
}
