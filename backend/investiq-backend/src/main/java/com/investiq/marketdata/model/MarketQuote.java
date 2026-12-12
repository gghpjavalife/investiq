package com.investiq.marketdata.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;

public record MarketQuote(
    String instrumentKey,
    String symbol,
    BigDecimal lastPrice,
    BigDecimal open,
    BigDecimal high,
    BigDecimal low,
    BigDecimal close,
    BigInteger volume,
    BigDecimal vwap,
    BigInteger openInterest,
    BigDecimal bestBid,
    BigInteger bestBidQuantity,
    BigInteger bestBidOrders,
    BigDecimal bestAsk,
    BigInteger bestAskQuantity,
    BigInteger bestAskOrders,
    BigDecimal bidAskSpreadPercentage,
    BigDecimal lowerCircuit,
    BigDecimal upperCircuit,
    boolean circuitLocked,
    String providerTimestamp,
    Instant timestamp
) {
}
