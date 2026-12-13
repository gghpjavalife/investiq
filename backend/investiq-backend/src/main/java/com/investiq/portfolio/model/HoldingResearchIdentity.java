package com.investiq.portfolio.model;

public record HoldingResearchIdentity(
    String symbol,
    String exchange,
    String instrumentKey
) {
}
