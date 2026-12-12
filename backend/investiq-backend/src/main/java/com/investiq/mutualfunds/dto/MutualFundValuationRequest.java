package com.investiq.mutualfunds.dto;

import java.util.List;

public record MutualFundValuationRequest(List<MutualFundHoldingRequest> holdings) {
}
