package com.investiq.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.brokers.service.AngelOneBrokerAdapter;
import com.investiq.brokers.service.DhanBrokerAdapter;
import com.investiq.brokers.service.UpstoxBrokerAdapter;
import com.investiq.brokers.service.ZerodhaBrokerAdapter;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BrokerAdapterTests {
    @Test
    void upstoxMapsHoldingAndAccountFieldsWithoutLosingSignedQuantity() {
        var adapter = new UpstoxBrokerAdapter();
        var positions = adapter.positions(List.of(Map.of(
            "trading_symbol", "ABC",
            "instrument_token", "BSE_EQ|INE123456789",
            "quantity", -3,
            "average_price", 101.5,
            "last_price", 98.25
        )));

        assertThat(positions).hasSize(1);
        assertThat(positions.getFirst().quantity()).isEqualByComparingTo("-3");
        assertThat(positions.getFirst().marketPrice()).isEqualByComparingTo("98.25");
        assertThat(positions.getFirst().exchange()).isEqualTo("BSE");
        assertThat(adapter.availableCash(Map.of("data", Map.of(
            "equity", Map.of("available_margin", 1234.5)
        )))).contains(new BigDecimal("1234.5"));
    }

    @Test
    void upstoxMapsMutualFundFieldsAndLeavesMissingValuesNull() {
        var adapter = new UpstoxBrokerAdapter();
        var holdings = adapter.mutualFundHoldings(Map.of("data", List.of(
            Map.of(
                "instrument_key", "INF200K01T51",
                "folio", "3108290884",
                "fund", "SBI SMALL CAP FUND",
                "quantity", new BigDecimal("110.123456789012345678"),
                "average_price", new BigDecimal("181.80000001"),
                "last_price", new BigDecimal("175.43"),
                "last_price_date", "2026-03-06",
                "pnl", new BigDecimal("-703.68"),
                "pledged_quantity", BigDecimal.ZERO
            ),
            Map.of("fund", "Fund without valuation", "quantity", BigDecimal.ZERO)
        )));

        assertThat(holdings).hasSize(2);
        assertThat(holdings.getFirst().instrumentKey()).isEqualTo("INF200K01T51");
        assertThat(holdings.getFirst().quantity())
            .isEqualByComparingTo("110.123456789012345678");
        assertThat(holdings.getFirst().averagePrice()).isEqualByComparingTo("181.80000001");
        assertThat(holdings.getFirst().pnl()).isEqualByComparingTo("-703.68");
        assertThat(holdings.get(1).lastPrice()).isNull();
        assertThat(holdings.get(1).folio()).isNull();
    }

    @Test
    void upstoxRejectsNegativeMutualFundQuantities() {
        var adapter = new UpstoxBrokerAdapter();
        assertThatThrownBy(() -> adapter.mutualFundHoldings(List.of(Map.of(
            "fund", "Invalid fund",
            "quantity", new BigDecimal("-1")
        )))).isInstanceOf(BrokerDataException.class);
    }

    @Test
    void zerodhaFiltersNonNseAndMapsNetPositionsAndHoldings() {
        var adapter = new ZerodhaBrokerAdapter();
        var positions = adapter.positions(Map.of("data", Map.of("net", List.of(
            Map.of("exchange", "NSE", "tradingsymbol", "ABC", "quantity", 2,
                "average_price", 10, "last_price", 12),
            Map.of("exchange", "BSE", "tradingsymbol", "OTHER", "quantity", 1,
                "average_price", 10, "last_price", 12)
        ))));
        var holdings = adapter.holdings(List.of(Map.of(
            "exchange", "NSE", "tradingsymbol", "XYZ", "quantity", 4,
            "average_price", 20, "last_price", 25
        )));

        assertThat(positions).hasSize(1);
        assertThat(positions.getFirst().symbol()).isEqualTo("ABC");
        assertThat(positions.getFirst().exchange()).isEqualTo("NSE");
        assertThat(holdings.getFirst().marketPrice()).isEqualByComparingTo("25");
    }

    @Test
    void dhanMapsReadOnlyFieldsAndDoesNotInventMissingMarketPrice() {
        var adapter = new DhanBrokerAdapter();
        var positions = adapter.positions(List.of(Map.of(
            "exchangeSegment", "NSE_EQ",
            "tradingSymbol", "ABC",
            "netQty", 5,
            "buyAvg", 100,
            "last_price", 101
        )));

        assertThat(positions).hasSize(1);
        assertThat(positions.getFirst().marketPrice()).isEqualByComparingTo("101");
        assertThat(positions.getFirst().exchange()).isEqualTo("NSE");
        assertThat(adapter.availableCash(List.of(Map.of("availableBalance", "800.25"))))
            .contains(new BigDecimal("800.25"));
    }

    @Test
    void angelOneRemovesEquitySuffixAndMapsRmsBalance() {
        var adapter = new AngelOneBrokerAdapter();
        var holdings = adapter.holdings(Map.of("data", List.of(Map.of(
            "tradingsymbol", "ABC-EQ",
            "quantity", 3,
            "averageprice", 14.5,
            "ltp", 15
        ))));

        assertThat(holdings.getFirst().symbol()).isEqualTo("ABC");
        assertThat(holdings.getFirst().marketPrice()).isEqualByComparingTo("15");
        assertThat(adapter.availableCash(Map.of("data", Map.of("availablecash", "99.5"))))
            .contains(new BigDecimal("99.5"));
    }

    @Test
    void requiredBrokerPricingIsRejectedAndDhanPositionsWithoutQuotesAreSkipped() {
        var upstox = new UpstoxBrokerAdapter();
        assertThatThrownBy(() -> upstox.holdings(List.of(Map.of(
            "trading_symbol", "ABC",
            "quantity", 1,
            "average_price", 10
        )))).isInstanceOf(BrokerDataException.class);

        var dhan = new DhanBrokerAdapter();
        assertThat(dhan.positions(List.of(Map.of(
            "exchangeSegment", "NSE_EQ",
            "tradingSymbol", "ABC",
            "netQty", 1,
            "buyAvg", 10
        )))).isEmpty();
    }
}
