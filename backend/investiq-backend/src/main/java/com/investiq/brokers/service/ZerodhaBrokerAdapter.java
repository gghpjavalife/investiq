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
public class ZerodhaBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT, BrokerCapability.HOLDINGS, BrokerCapability.POSITIONS
    );

    @Override public BrokerId id() { return BrokerId.ZERODHA; }
    @Override public String displayName() { return "Zerodha"; }
    @Override public BrokerAuthMethod authMethod() { return BrokerAuthMethod.ZERODHA_REQUEST_TOKEN; }
    @Override public Set<BrokerCapability> capabilities() { return CAPABILITIES; }

    @Override
    public Optional<BigDecimal> availableCash(Object payload) {
        var root = BrokerPayloads.map(payload, "account");
        Object dataValue = root.get("data");
        var data = dataValue instanceof java.util.Map<?, ?> nested ? nested : root;
        Object availableValue = data.get("available");
        var available = availableValue instanceof java.util.Map<?, ?> nested ? nested : data;
        Object value = BrokerPayloads.first(available, "cash", "live_balance", "liveBalance");
        return Optional.of(BrokerPayloads.number(value, "available cash"));
    }

    @Override public List<HoldingInput> positions(Object payload) {
        Object rows = payload;
        if (payload instanceof java.util.Map<?, ?> root) {
            Object data = root.get("data");
            var dataMap = data instanceof java.util.Map<?, ?> nested ? nested : root;
            Object net = dataMap.get("net");
            rows = net == null ? data : net;
        }
        return mapRows(rows, true);
    }

    @Override public List<HoldingInput> holdings(Object payload) {
        return mapRows(payload, false);
    }

    private List<HoldingInput> mapRows(Object payload, boolean positions) {
        return BrokerPayloads.list(payload, positions ? "positions" : "holdings").stream()
            .map(value -> BrokerPayloads.map(value, "holding"))
            .filter(BrokerPayloads::isNse)
            .map(row -> {
                String symbol = BrokerPayloads.text(row, "tradingsymbol", "trading_symbol");
                BigDecimal quantity = BrokerPayloads.number(
                    BrokerPayloads.first(row, "quantity"), "quantity"
                );
                if (positions && quantity.signum() == 0) {
                    return null;
                }
                BigDecimal price = BrokerPayloads.number(
                    BrokerPayloads.first(row, "last_price", "lastPrice"), "market price"
                );
                if (symbol.isBlank() || (!positions
                    && (quantity.signum() <= 0 || price.signum() <= 0))) {
                    return null;
                }
                if (positions && price.signum() <= 0) {
                    return null;
                }
                return BrokerPayloads.holding(
                    symbol,
                    quantity,
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, "average_price", "averagePrice"),
                        "average price"
                    ),
                    price,
                    BrokerPayloads.exchange(row)
                );
            })
            .filter(java.util.Objects::nonNull)
            .toList();
    }
}
