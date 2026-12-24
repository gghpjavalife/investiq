package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerAuthMethod;
import com.investiq.brokers.model.BrokerCapability;
import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerMutualFundHolding;
import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.portfolio.model.HoldingInput;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class UpstoxBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT,
        BrokerCapability.HOLDINGS,
        BrokerCapability.POSITIONS,
        BrokerCapability.MUTUAL_FUND_HOLDINGS
    );

    @Override public BrokerId id() { return BrokerId.UPSTOX; }
    @Override public String displayName() { return "Upstox"; }
    @Override public BrokerAuthMethod authMethod() { return BrokerAuthMethod.UPSTOX_OAUTH2; }
    @Override public Set<BrokerCapability> capabilities() { return CAPABILITIES; }

    @Override
    public Optional<BigDecimal> availableCash(Object payload) {
        var root = BrokerPayloads.map(payload, "account");
        var data = root.get("data") instanceof java.util.Map<?, ?> nested ? nested : root;
        Object equity = data.get("equity");
        var funds = equity instanceof java.util.Map<?, ?> nested ? nested : data;
        Object value = BrokerPayloads.first(funds, "available_margin", "availableMargin");
        return Optional.of(BrokerPayloads.number(value, "available cash"));
    }

    @Override public List<HoldingInput> positions(Object payload) {
        return mapRows(payload, true);
    }

    @Override public List<HoldingInput> holdings(Object payload) {
        return mapRows(payload, false);
    }

    @Override
    public List<BrokerMutualFundHolding> mutualFundHoldings(Object payload) {
        return BrokerPayloads.list(payload, "mutual-fund holdings").stream()
            .map(value -> BrokerPayloads.map(value, "mutual-fund holding"))
            .map(row -> new BrokerMutualFundHolding(
                optionalText(row, "instrument_key"),
                optionalText(row, "folio"),
                optionalText(row, "fund"),
                nonNegative(row, "quantity"),
                nonNegative(row, "average_price"),
                nonNegative(row, "last_price"),
                optionalText(row, "last_price_date"),
                BrokerPayloads.optionalNumber(row, "pnl"),
                nonNegative(row, "pledged_quantity"),
                null,
                null,
                null,
                null
            ))
            .toList();
    }

    private BigDecimal nonNegative(java.util.Map<?, ?> row, String field) {
        BigDecimal value = BrokerPayloads.optionalNumber(row, field);
        if (value != null && value.signum() < 0) {
            throw new BrokerDataException(
                "Upstox returned an invalid mutual-fund " + field + "."
            );
        }
        return value;
    }

    private String optionalText(java.util.Map<?, ?> row, String field) {
        String value = BrokerPayloads.text(row, field);
        return value.isBlank() ? null : value;
    }

    private List<HoldingInput> mapRows(Object payload, boolean positions) {
        return BrokerPayloads.list(payload, positions ? "positions" : "holdings").stream()
            .map(value -> BrokerPayloads.map(value, "holding"))
            .map(row -> {
                BigDecimal quantity = BrokerPayloads.number(
                    BrokerPayloads.first(row, "quantity"), "quantity"
                );
                if (positions && quantity.signum() == 0 || !positions && quantity.signum() <= 0) {
                    return null;
                }
                return BrokerPayloads.holding(
                    BrokerPayloads.text(row, "trading_symbol", "tradingsymbol"),
                    quantity,
                    BrokerPayloads.number(BrokerPayloads.first(row, "average_price"), "average price"),
                    BrokerPayloads.number(BrokerPayloads.first(row, "last_price"), "market price"),
                    BrokerPayloads.exchange(row)
                );
            })
            .filter(java.util.Objects::nonNull)
            .toList();
    }
}
