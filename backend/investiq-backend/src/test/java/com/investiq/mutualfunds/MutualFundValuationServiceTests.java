package com.investiq.mutualfunds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.mutualfunds.dto.MutualFundHoldingRequest;
import com.investiq.mutualfunds.dto.MutualFundValuationRequest;
import com.investiq.mutualfunds.exception.MutualFundValidationException;
import com.investiq.mutualfunds.service.MutualFundValuationService;
import com.investiq.portfolio.service.PortfolioCalculationService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class MutualFundValuationServiceTests {
    private final MutualFundValuationService service =
        new MutualFundValuationService(new PortfolioCalculationService());

    @Test
    void pythonImportFixtureNormalizesOptionalMetadataAndValues() throws IOException {
        MutualFundValuationRequest request = new ObjectMapper().readValue(
            fixture("mutualfunds/python-mf-optional-columns.json"),
            MutualFundValuationRequest.class
        );

        var result = service.value(request);

        assertThat(result.investedValue()).isEqualByComparingTo("200");
        assertThat(result.currentValue()).isEqualByComparingTo("220");
        assertThat(result.profitLoss()).isEqualByComparingTo("20");
        assertThat(result.returnPercentage()).isEqualByComparingTo("10");
        assertThat(result.holdings()).hasSize(1);
        var fund = result.holdings().getFirst();
        assertThat(fund.fund()).isEqualTo("Index fund");
        assertThat(fund.folio()).isEmpty();
        assertThat(fund.isin()).isEmpty();
        assertThat(fund.navDate()).isEmpty();
        assertThat(fund.units()).isEqualByComparingTo("2");
        assertThat(fund.investedValue()).isEqualByComparingTo("200");
        assertThat(fund.currentValue()).isEqualByComparingTo("220");
        assertThat(fund.profitLoss()).isEqualByComparingTo("20");
        assertThat(fund.returnPercentage()).isEqualByComparingTo("10");
    }

    @Test
    void aggregatesFixtureFundRowsAndKeepsInputOrder() {
        var result = service.value(new MutualFundValuationRequest(List.of(
            holding(" Index Fund ", "10", "50", "60", "folio-a", "INF000000001", "2026-10-01"),
            holding("Index fund", "2", "100", "110", null, null, null)
        )));

        assertThat(result.investedValue()).isEqualByComparingTo("700");
        assertThat(result.currentValue()).isEqualByComparingTo("820");
        assertThat(result.profitLoss()).isEqualByComparingTo("120");
        assertThat(result.returnPercentage()).isEqualByComparingTo("17.14285714");
        assertThat(result.holdings()).extracting(fund -> fund.fund())
            .containsExactly("Index Fund", "Index fund");
        assertThat(result.holdings().getFirst().folio()).isEqualTo("folio-a");
        assertThat(result.holdings().getFirst().isin()).isEqualTo("INF000000001");
        assertThat(result.holdings().getFirst().navDate()).isEqualTo("2026-10-01");
    }

    @Test
    void zeroUnitsAreValidAndZeroInvestedValueHasZeroReturn() {
        var result = service.value(new MutualFundValuationRequest(List.of(
            holding("Index fund", "0", "100", "110", null, null, null)
        )));

        assertThat(result.investedValue()).isEqualByComparingTo("0");
        assertThat(result.currentValue()).isEqualByComparingTo("0");
        assertThat(result.profitLoss()).isEqualByComparingTo("0");
        assertThat(result.returnPercentage()).isEqualByComparingTo("0");
    }

    @Test
    void roundsNavValuationAndReturnsAtTheSharedEightDecimalContract() {
        var result = service.value(new MutualFundValuationRequest(List.of(
            holding(
                "Precision fund",
                "1",
                "1.000000005",
                "1.000000015",
                null,
                null,
                null
            )
        )));

        assertThat(result.investedValue()).isEqualByComparingTo("1.00000001");
        assertThat(result.currentValue()).isEqualByComparingTo("1.00000002");
        assertThat(result.profitLoss()).isEqualByComparingTo("0.00000001");
        assertThat(result.returnPercentage()).isEqualByComparingTo("0.00000100");
        assertThat(result.holdings().getFirst().returnPercentage())
            .isEqualByComparingTo("0.00000100");
    }

    @Test
    void missingOrNonPositiveLatestNavIsRejected() {
        assertInvalid(holding("Fund", "1", "10", null, null, null, null));
        assertInvalid(holding("Fund", "1", "10", "0", null, null, null));
        assertInvalid(holding("Fund", null, "10", "11", null, null, null));
        assertInvalid(holding("Fund", "1", null, "11", null, null, null));
    }

    @Test
    void negativeUnitsOrCostNavAreRejected() {
        assertInvalid(holding("Fund", "-1", "10", "11", null, null, null));
        assertInvalid(holding("Fund", "1", "-10", "11", null, null, null));
    }

    @Test
    void missingFundNamesUseThePythonValidationMessage() {
        assertThatThrownBy(() -> service.value(new MutualFundValuationRequest(List.of(
            holding("  ", "1", "10", "11", null, null, null)
        ))))
            .isInstanceOf(MutualFundValidationException.class)
            .hasMessage("Every mutual-fund row must include a fund name.");
    }

    @Test
    void explicitEmptyHoldingsProduceAnEmptyZeroValuation() {
        var result = service.value(new MutualFundValuationRequest(List.of()));

        assertThat(result.holdings()).isEmpty();
        assertThat(result.investedValue()).isEqualByComparingTo("0");
        assertThat(result.currentValue()).isEqualByComparingTo("0");
        assertThat(result.profitLoss()).isEqualByComparingTo("0");
        assertThat(result.returnPercentage()).isEqualByComparingTo("0");
    }

    @Test
    void missingHoldingsListMatchesThePythonRequiredColumnsError() {
        assertThatThrownBy(() -> service.value(new MutualFundValuationRequest(null)))
            .isInstanceOf(MutualFundValidationException.class)
            .hasMessage(
                "Mutual-fund data must include Fund, Units, Avg_NAV, and Latest_NAV columns."
            );
    }

    private MutualFundHoldingRequest holding(
        String fund,
        String units,
        String averageNav,
        String latestNav,
        String folio,
        String isin,
        String navDate
    ) {
        return new MutualFundHoldingRequest(
            fund,
            folio,
            isin,
            decimal(units),
            decimal(averageNav),
            decimal(latestNav),
            navDate
        );
    }

    private BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private void assertInvalid(MutualFundHoldingRequest holding) {
        assertThatThrownBy(() -> service.value(
            new MutualFundValuationRequest(List.of(holding))
        ))
            .isInstanceOf(MutualFundValidationException.class)
            .hasMessage("The CSV contains invalid units, cost NAV, or latest NAV.");
    }

    private String fixture(String path) throws IOException {
        try (var input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
