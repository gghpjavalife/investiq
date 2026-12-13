package com.investiq.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.brokers.service.AngelOneBrokerAdapter;
import com.investiq.brokers.service.CustomBrokerAdapter;
import com.investiq.brokers.service.CustomBrokerConfigurationPolicy;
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
    void customAdapterMapsCanonicalAndLegacyFieldNames() {
        var adapter = new CustomBrokerAdapter();
        var holdings = adapter.holdings(Map.of("data", List.of(Map.of(
            "ticker", "ABC",
            "quantity", 2,
            "avg_price", 7,
            "ltp", 8
        ))));

        assertThat(holdings.getFirst().symbol()).isEqualTo("ABC");
        assertThat(holdings.getFirst().averageCost()).isEqualByComparingTo("7");
        assertThat(holdings.getFirst().marketPrice()).isEqualByComparingTo("8");
    }

    @Test
    void customBrokerConfigurationRejectsUnapprovedHostsAndUnsafePaths() {
        var policy = new CustomBrokerConfigurationPolicy();

        assertThat(policy.validateBaseUri(
            "https://broker.example/api", Set.of("broker.example")
        ).getHost()).isEqualTo("broker.example");
        org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
            .isThrownBy(() -> policy.validateBaseUri(
                "https://127.0.0.1/api", Set.of("127.0.0.1")
            ));
        org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
            .isThrownBy(() -> policy.validateEndpointPaths(Map.of(
                "account", "/account",
                "positions", "/positions",
                "holdings", "/../admin"
            )));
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
