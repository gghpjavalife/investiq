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
public class CustomBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT, BrokerCapability.HOLDINGS, BrokerCapability.POSITIONS
    );

    @Override public BrokerId id() { return BrokerId.CUSTOM; }
    @Override public String displayName() { return "Custom read-only broker"; }
    @Override public BrokerAuthMethod authMethod() { return BrokerAuthMethod.CUSTOM_OPERATOR_CONFIG; }
    @Override public Set<BrokerCapability> capabilities() { return CAPABILITIES; }

    @Override
    public Optional<BigDecimal> availableCash(Object payload) {
        Object data = payload;
        if (payload instanceof java.util.Map<?, ?> root) {
            data = root.containsKey("data") ? root.get("data") : payload;
            if (data instanceof java.util.Map<?, ?> nested) {
                return Optional.of(BrokerPayloads.number(
                    BrokerPayloads.first(nested, "balance", "available_cash", "availableCash"),
                    "available cash"
                ));
            }
        }
        return Optional.of(BrokerPayloads.number(data, "available cash"));
    }

    @Override public List<HoldingInput> positions(Object payload) {
        return mapRows(payload, "positions");
    }

    @Override public List<HoldingInput> holdings(Object payload) {
        return mapRows(payload, "holdings");
    }

    private List<HoldingInput> mapRows(Object payload, String collection) {
        Object rows = payload;
        if (payload instanceof java.util.Map<?, ?> root) {
            rows = root.containsKey(collection) ? root.get(collection) : root.get("data");
            if (rows instanceof java.util.Map<?, ?> nested) {
                rows = nested.get(collection);
            }
        }
        return BrokerPayloads.list(rows, collection).stream()
            .map(value -> BrokerPayloads.map(value, "holding"))
            .map(row -> {
                String symbol = BrokerPayloads.text(row, "Ticker", "ticker", "symbol");
                BigDecimal quantity = BrokerPayloads.number(
                    BrokerPayloads.first(row, "Qty", "qty", "quantity"), "quantity"
                );
                return BrokerPayloads.holding(
                    symbol,
                    quantity,
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, "Avg_Price", "avg_price", "average_price"),
                        "average price"
                    ),
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, "LTP", "ltp", "last_price"),
                        "market price"
                    ),
                    BrokerPayloads.exchange(row)
                );
            })
            .filter(java.util.Objects::nonNull)
            .toList();
    }
}
