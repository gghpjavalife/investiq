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
public class AngelOneBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT, BrokerCapability.HOLDINGS, BrokerCapability.POSITIONS
    );

    @Override public BrokerId id() { return BrokerId.ANGEL_ONE; }
    @Override public String displayName() { return "Angel One"; }
    @Override public BrokerAuthMethod authMethod() { return BrokerAuthMethod.ANGEL_ONE_CREDENTIAL_TOTP; }
    @Override public Set<BrokerCapability> capabilities() { return CAPABILITIES; }

    @Override
    public Optional<BigDecimal> availableCash(Object payload) {
        var root = BrokerPayloads.map(payload, "account");
        Object dataValue = root.get("data");
        var data = dataValue instanceof java.util.Map<?, ?> nested ? nested : root;
        Object value = BrokerPayloads.first(data, "availablecash", "availableCash");
        return Optional.of(BrokerPayloads.number(value, "available cash"));
    }

    @Override public List<HoldingInput> positions(Object payload) {
        return mapRows(payload, true);
    }

    @Override public List<HoldingInput> holdings(Object payload) {
        return mapRows(payload, false);
    }

    private List<HoldingInput> mapRows(Object payload, boolean positions) {
        Object rows = payload;
        if (payload instanceof java.util.Map<?, ?> root) {
            rows = root.get("data");
        }
        return BrokerPayloads.list(rows, positions ? "positions" : "holdings").stream()
            .map(value -> BrokerPayloads.map(value, "holding"))
            .map(row -> {
                String symbol = BrokerPayloads.text(row, "tradingsymbol", "symbol")
                    .replaceFirst("-EQ$", "");
                BigDecimal quantity = BrokerPayloads.number(
                    BrokerPayloads.first(row, positions ? new String[] {"netqty", "quantity"}
                        : new String[] {"quantity"}), "quantity"
                );
                if (symbol.isBlank() || (positions && quantity.signum() == 0)
                    || (!positions && quantity.signum() <= 0)) {
                    return null;
                }
                return BrokerPayloads.holding(
                    symbol,
                    quantity,
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, "avgnetprice", "averageprice", "avgprice"),
                        "average price"
                    ),
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, "ltp", "last_price", "lastPrice"),
                        "market price"
                    ),
                    BrokerPayloads.exchange(row)
                );
            })
            .filter(java.util.Objects::nonNull)
            .toList();
    }
}
