package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.brokers.model.BrokerMutualFundHolding;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class BrokerMutualFundValuationServiceTests {
    private final BrokerMutualFundValuationService service =
        new BrokerMutualFundValuationService();

    @Test
    void usesReportedPnlAndCalculatesValuesAndPortfolioAllocationSafely() {
        var result = service.value(List.of(
            holding("Fund A", "2", "10", "12", "4"),
            holding("Fund B", "1", null, "24", "3"),
            holding("Fund C", "0", "100", "20", "0")
        ));
        result = service.allocate(result, new BigDecimal("48"));

        assertThat(result.get(0).investedValue()).isEqualByComparingTo("20.00000000");
        assertThat(result.get(0).marketValue()).isEqualByComparingTo("24.00000000");
        assertThat(result.get(0).pnl()).isEqualByComparingTo("4");
        assertThat(result.get(0).returnPercentage()).isEqualByComparingTo("20.00000000");
        assertThat(result.get(0).allocationPercentage()).isEqualByComparingTo("50.00000000");
        assertThat(result.get(1).investedValue()).isNull();
        assertThat(result.get(1).marketValue()).isEqualByComparingTo("24.00000000");
        assertThat(result.get(1).returnPercentage()).isNull();
        assertThat(result.get(1).allocationPercentage()).isEqualByComparingTo("50.00000000");
        assertThat(result.get(2).investedValue()).isEqualByComparingTo("0E-8");
        assertThat(result.get(2).marketValue()).isEqualByComparingTo("0E-8");
        assertThat(result.get(2).returnPercentage()).isNull();
        assertThat(result.get(2).allocationPercentage()).isEqualByComparingTo("0E-8");
    }

    @Test
    void doesNotCalculateValuesWithoutQuantityOrNav() {
        var result = service.value(List.of(
            holding("Missing quantity", null, "10", "12", "1"),
            holding("Missing NAV", "2", "10", null, "1")
        ));

        assertThat(result.get(0).investedValue()).isNull();
        assertThat(result.get(0).marketValue()).isNull();
        assertThat(result.get(1).investedValue()).isEqualByComparingTo("20.00000000");
        assertThat(result.get(1).marketValue()).isNull();
    }

    private BrokerMutualFundHolding holding(
        String fund,
        String quantity,
        String averagePrice,
        String lastPrice,
        String pnl
    ) {
        return new BrokerMutualFundHolding(
            null,
            null,
            fund,
            decimal(quantity),
            decimal(averagePrice),
            decimal(lastPrice),
            null,
            decimal(pnl),
            null,
            null,
            null,
            null,
            null
        );
    }

    private BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }
}
