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
public class DhanBrokerAdapter implements BrokerAdapter {
    private static final Set<BrokerCapability> CAPABILITIES = Set.of(
        BrokerCapability.ACCOUNT, BrokerCapability.HOLDINGS, BrokerCapability.POSITIONS
    );

    @Override public BrokerId id() { return BrokerId.DHAN; }
    @Override public String displayName() { return "Dhan"; }
    @Override public BrokerAuthMethod authMethod() { return BrokerAuthMethod.DHAN_CONSENT; }
    @Override public Set<BrokerCapability> capabilities() { return CAPABILITIES; }

    @Override
    public Optional<BigDecimal> availableCash(Object payload) {
        Object value = payload;
        if (payload instanceof List<?> rows) {
            value = rows.isEmpty() ? null : rows.get(0);
        }
        var data = BrokerPayloads.map(value, "account");
        if (data.get("data") instanceof List<?> rows) {
            data = rows.isEmpty() ? java.util.Map.of() : BrokerPayloads.map(rows.get(0), "account");
        } else if (data.get("data") instanceof java.util.Map<?, ?> nested) {
            data = nested;
        }
        Object cash = BrokerPayloads.first(
            data, "availableBalance", "availabelBalance", "withdrawableBalance", "sodLimit"
        );
        return Optional.of(BrokerPayloads.number(cash, "available cash"));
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
            .filter(row -> "NSE_EQ".equalsIgnoreCase(
                BrokerPayloads.text(row, "exchangeSegment", "exchange_segment")
            ))
            .map(row -> {
                String symbol = BrokerPayloads.text(row, "tradingSymbol", "trading_symbol");
                BigDecimal quantity = BrokerPayloads.numberOrZero(
                    BrokerPayloads.first(row, positions ? new String[] {"netQty", "net_qty"}
                        : new String[] {"totalQty", "total_qty"}), "quantity"
                );
                if (symbol.isBlank() || (positions && quantity.signum() == 0)
                    || (!positions && quantity.signum() <= 0)) {
                    return null;
                }
                Object marketPrice = BrokerPayloads.first(
                    row, "last_price", "lastPrice", "ltp"
                );
                if (positions && marketPrice == null) {
                    return null;
                }
                BigDecimal mappedPrice = BrokerPayloads.number(marketPrice, "market price");
                if (positions && mappedPrice.signum() <= 0) {
                    return null;
                }
                return BrokerPayloads.holding(
                    symbol,
                    quantity,
                    BrokerPayloads.number(
                        BrokerPayloads.first(row, positions
                            ? new String[] {"buyAvg", "costPrice", "buy_avg"}
                            : new String[] {"avgCostPrice", "avg_cost_price"}),
                        "average price"
                    ),
                    mappedPrice,
                    BrokerPayloads.exchange(row)
                );
            })
            .filter(java.util.Objects::nonNull)
            .toList();
    }
}
