package com.investiq.brokers.service;

import com.investiq.brokers.model.BrokerAuthMethod;
import com.investiq.brokers.model.BrokerCapability;
import com.investiq.brokers.model.BrokerId;
import com.investiq.portfolio.model.HoldingInput;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class UpstoxBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT, BrokerCapability.HOLDINGS, BrokerCapability.POSITIONS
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
