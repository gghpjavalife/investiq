package com.investiq.portfolio.model;

public record PublishedEquityScannerListing(
    String ticker,
    String instrumentKey,
    String exchange,
    String sector,
    Boolean isFno
) {
}
