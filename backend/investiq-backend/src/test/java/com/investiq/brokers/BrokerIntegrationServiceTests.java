package com.investiq.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerAccountIdentity;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.brokers.model.BrokerSyncFeed;
import com.investiq.brokers.model.BrokerSyncFeedDiagnostic;
import com.investiq.brokers.model.BrokerSyncFeedStatus;
import com.investiq.brokers.service.AngelOneBrokerAdapter;
import com.investiq.brokers.service.BrokerAdapterRegistry;
import com.investiq.brokers.service.BrokerIntegrationService;
import com.investiq.brokers.service.BrokerReadOnlyClient;
import com.investiq.brokers.service.DhanBrokerAdapter;
import com.investiq.brokers.service.UpstoxBrokerAdapter;
import com.investiq.brokers.service.ZerodhaBrokerAdapter;
import com.investiq.portfolio.model.HoldingResearchEnrichment;
import com.investiq.portfolio.model.HoldingResearchIdentity;
import com.investiq.portfolio.repository.TursoResearchRepository;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.security.AuthenticatedOwnerResolver;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class BrokerIntegrationServiceTests {
    @Test
    void syncValuesUpstoxMutualFundsWithoutDroppingRowsWithIncompletePrices() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        Instant fetchedAt = Instant.parse("2026-03-06T00:00:00Z");
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        diagnostics.put(BrokerSyncFeed.MUTUAL_FUNDS, diagnostic(
            BrokerSyncFeedStatus.SUCCESS, null, "Mutual-fund holdings refreshed."
        ));
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            null,
            List.of(),
            List.of(),
            Map.of("data", List.of(
                Map.of(
                    "instrument_key", "INF200K01T51",
                    "folio", "3108290884",
                    "fund", "SBI SMALL CAP FUND",
                    "quantity", new BigDecimal("2"),
                    "average_price", new BigDecimal("10"),
                    "last_price", new BigDecimal("12"),
                    "pnl", new BigDecimal("4"),
                    "pledged_quantity", BigDecimal.ZERO
                ),
                Map.of(
                    "instrument_key", "INF179K01WM1",
                    "fund", "Fund with missing cost",
                    "quantity", BigDecimal.ONE,
                    "last_price", new BigDecimal("24"),
                    "pnl", new BigDecimal("3")
                )
            )),
            null,
            fetchedAt,
            diagnostics
        ));

        var result = service(client).sync(owner, BrokerId.UPSTOX);

        assertThat(result.mutualFundHoldings()).hasSize(2);
        assertThat(result.mutualFundHoldings().getFirst().investedValue())
            .isEqualByComparingTo("20.00000000");
        assertThat(result.mutualFundHoldings().getFirst().marketValue())
            .isEqualByComparingTo("24.00000000");
        assertThat(result.mutualFundHoldings().getFirst().pnl())
            .isEqualByComparingTo("4");
        assertThat(result.mutualFundHoldings().getFirst().returnPercentage())
            .isEqualByComparingTo("20.00000000");
        assertThat(result.mutualFundHoldings().getFirst().allocationPercentage())
            .isEqualByComparingTo("100.00000000");
        assertThat(result.mutualFundHoldings().get(1).investedValue()).isNull();
        assertThat(result.mutualFundHoldings().get(1).marketValue())
            .isEqualByComparingTo("24.00000000");
        assertThat(result.mutualFunds().holdings()).hasSize(1);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
    }

    @Test
    void malformedMutualFundFeedIsAnErrorWithoutChangingOtherFeedStatuses() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        diagnostics.put(BrokerSyncFeed.MUTUAL_FUNDS, diagnostic(
            BrokerSyncFeedStatus.SUCCESS, null, "Mutual-fund holdings refreshed."
        ));
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            null,
            List.of(),
            List.of(),
            Map.of("data", "not-an-array"),
            null,
            Instant.now(),
            diagnostics
        ));

        var result = service(client).sync(owner, BrokerId.UPSTOX);

        assertThat(result.mutualFundHoldings()).isEmpty();
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.ERROR);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.TRADING).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.EQUITY).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
    }

    @Test
    void syncPreservesVerifiedTursoResearchInBrokerAndPortfolioResponses() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        TursoResearchRepository turso = Mockito.mock(TursoResearchRepository.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            Map.of("data", Map.of("equity", Map.of("available_margin", 500))),
            List.of(),
            List.of(Map.of(
                "trading_symbol", "BSE",
                "instrument_token", "NSE_EQ|INE118H01025",
                "quantity", 5,
                "average_price", 3_400,
                "last_price", 4_085
            )),
            Instant.parse("2026-12-14T00:00:00Z")
        ));
        HoldingResearchEnrichment research = new HoldingResearchEnrichment(
            "NSE_EQ|INE118H01025",
            "BUY",
            new BigDecimal("1.25"),
            new BigDecimal("8.5"),
            new BigDecimal("22.0"),
            "3–12M • 3Y+",
            14,
            "All Gates Passed",
            "BUY (82%)",
            true,
            "20261211_153211_997231",
            "2026-12-11T15:32:12.015+05:30",
            "2026-12-11T15:32:12.015+05:30",
            1.3,
            null,
            "VERIFIED"
        );
        when(turso.findForResearchIdentities(Mockito.anyList()))
            .thenReturn(Map.of("BSE", research));
        var registry = new BrokerAdapterRegistry(List.of(
            new UpstoxBrokerAdapter(),
            new ZerodhaBrokerAdapter(),
            new AngelOneBrokerAdapter(),
            new DhanBrokerAdapter()
        ));
        var service = new BrokerIntegrationService(
            client,
            registry,
            new PortfolioCalculationService(),
            turso
        );

        var result = service.sync(owner, BrokerId.UPSTOX);

        assertThat(result.holdings().holdings().getFirst().enrichment())
            .satisfies(enrichment -> {
                assertThat(enrichment.action()).isEqualTo("BUY");
                assertThat(enrichment.researchStatus()).isEqualTo("VERIFIED");
                assertThat(enrichment.horizon()).isEqualTo("3–12M • 3Y+");
                assertThat(enrichment.positiveChecks()).isEqualTo(14);
                assertThat(enrichment.gateReason()).isEqualTo("All Gates Passed");
                assertThat(enrichment.researchBatchId()).isEqualTo("20261211_153211_997231");
            });
        assertThat(result.portfolio().holdings().getFirst().enrichment().action()).isEqualTo("BUY");
        verify(turso).findForResearchIdentities(List.of(
            new HoldingResearchIdentity("BSE", "NSE", null)
        ));
    }

    @Test
    void syncScopesReadToAuthenticatedOwnerAndReusesPortfolioCalculations() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        Instant fetchedAt = Instant.parse("2026-01-01T00:00:00Z");
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            Map.of("data", Map.of("equity", Map.of("available_margin", 500))),
            List.of(Map.of(
                "trading_symbol", "XYZ",
                "instrument_token", "BSE_EQ|INE123456789",
                "quantity", -1,
                "average_price", 10,
                "last_price", 12
            )),
            List.of(Map.of(
                "trading_symbol", "ABC",
                "instrument_token", "NSE_EQ|INE987654321",
                "quantity", 2,
                "average_price", 10,
                "last_price", 12
            )),
            fetchedAt
        ));
        var registry = new BrokerAdapterRegistry(List.of(
            new UpstoxBrokerAdapter(),
            new ZerodhaBrokerAdapter(),
            new AngelOneBrokerAdapter(),
            new DhanBrokerAdapter()
        ));
        var service = new BrokerIntegrationService(
            client,
            registry,
            new PortfolioCalculationService()
        );

        var result = service.sync(owner, BrokerId.UPSTOX);

        verify(client).fetch(owner, BrokerId.UPSTOX);
        assertThat(result.availableCash()).isEqualByComparingTo("500");
        assertThat(result.holdings().holdings()).hasSize(1);
        assertThat(result.holdings().grossExposure()).isEqualByComparingTo("24.00000000");
        assertThat(result.positions().holdings().getFirst().quantity())
            .isEqualByComparingTo("-1.00000000");
        assertThat(result.positions().holdings().getFirst().exchange()).isEqualTo("BSE");
        assertThat(result.portfolio().holdings()).hasSize(2);
        assertThat(result.portfolio().holdings().get(1).assetType()).isEqualTo("Trading");
        assertThat(result.portfolio().holdings().get(1).exchange()).isEqualTo("BSE");
        assertThat(result.fetchedAt()).isEqualTo(fetchedAt);
        assertThat(result.attemptedAt()).isNotNull();
        assertThat(result.lastSuccessfulSyncAt()).isEqualTo(fetchedAt);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
    }

    @Test
    void syncPreservesSuccessfulFeedsAndExposesRetryMetadataForPartialFailure() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        Instant fetchedAt = Instant.parse("2026-01-01T00:00:00Z");
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        Instant providerRetryAt = Instant.now().plusSeconds(7_200);
        diagnostics.put(BrokerSyncFeed.CASH, new BrokerSyncFeedDiagnostic(
            BrokerSyncFeedStatus.ERROR,
            "Cash is temporarily unavailable.",
            Instant.now(),
            null,
            423,
            providerRetryAt,
            null
        ));
        diagnostics.put(BrokerSyncFeed.TRADING, diagnostic(
            BrokerSyncFeedStatus.SUCCESS, null, "Trading positions refreshed."
        ));
        diagnostics.put(BrokerSyncFeed.EQUITY, diagnostic(
            BrokerSyncFeedStatus.SUCCESS, null, "Equity holdings refreshed."
        ));
        diagnostics.put(BrokerSyncFeed.MUTUAL_FUNDS, diagnostic(
            BrokerSyncFeedStatus.UNSUPPORTED, null, "Mutual funds are unsupported."
        ));
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            null,
            List.of(Map.of(
                "trading_symbol", "XYZ",
                "quantity", -1,
                "average_price", 10,
                "last_price", 12
            )),
            List.of(Map.of(
                "trading_symbol", "ABC",
                "quantity", 2,
                "average_price", 10,
                "last_price", 12
            )),
            null,
            new BrokerAccountIdentity("Synthetic account", "synthetic-account"),
            fetchedAt,
            diagnostics
        ));
        var service = service(client);

        var result = service.sync(owner, BrokerId.UPSTOX);

        assertThat(result.availableCash()).isNull();
        assertThat(result.holdings().holdings()).hasSize(1);
        assertThat(result.positions().holdings()).hasSize(1);
        assertThat(result.portfolio().holdings()).hasSize(2);
        assertThat(result.accountIdentity().identifier()).isEqualTo("synthetic-account");
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).httpStatus())
            .isEqualTo(423);
        Instant expectedRetryAt = result.attemptedAt().plusSeconds(600);
        var attemptedLocal = result.attemptedAt().atZone(ZoneId.of("Asia/Kolkata"));
        LocalTime attemptedTime = attemptedLocal.toLocalTime();
        if (attemptedTime.isBefore(LocalTime.of(1, 30))) {
            Instant settlementEnd = attemptedLocal.toLocalDate()
                .atTime(1, 30)
                .atZone(ZoneId.of("Asia/Kolkata"))
                .toInstant();
            if (settlementEnd.isAfter(expectedRetryAt)) {
                expectedRetryAt = settlementEnd;
            }
        } else if (!attemptedTime.isBefore(LocalTime.of(23, 55))) {
            Instant settlementEnd = attemptedLocal.toLocalDate().plusDays(1)
                .atTime(1, 30)
                .atZone(ZoneId.of("Asia/Kolkata"))
                .toInstant();
            if (settlementEnd.isAfter(expectedRetryAt)) {
                expectedRetryAt = settlementEnd;
            }
        }
        assertThat(result.nextAutoRefreshAt()).isEqualTo(expectedRetryAt);
        assertThat(result.nextAutoRefreshAt()).isBefore(providerRetryAt);
        assertThat(result.lastSuccessfulSyncAt()).isEqualTo(fetchedAt);
    }

    @Test
    void syncReturnsAttemptAndDiagnosticsWhenEveryFeedFails() {
        BrokerReadOnlyClient client = Mockito.mock(BrokerReadOnlyClient.class);
        var owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        var diagnostics = new EnumMap<BrokerSyncFeed, BrokerSyncFeedDiagnostic>(
            BrokerSyncFeed.class
        );
        for (BrokerSyncFeed feed : List.of(
            BrokerSyncFeed.CASH,
            BrokerSyncFeed.TRADING,
            BrokerSyncFeed.EQUITY,
            BrokerSyncFeed.MUTUAL_FUNDS
        )) {
            diagnostics.put(feed, diagnostic(
                BrokerSyncFeedStatus.ERROR, 503, "Broker feed is unavailable."
            ));
        }
        when(client.fetch(owner, BrokerId.UPSTOX)).thenReturn(new BrokerReadOnlySnapshot(
            null, null, null, null, null, Instant.now(), diagnostics
        ));

        var result = service(client).sync(owner, BrokerId.UPSTOX);

        assertThat(result.lastSuccessfulSyncAt()).isNull();
        assertThat(result.portfolio().holdings()).isEmpty();
        assertThat(result.attemptedAt()).isNotNull();
        assertThat(result.nextAutoRefreshAt())
            .isEqualTo(result.attemptedAt().plusSeconds(60));
        assertThat(result.feedDiagnostics()).containsKeys(
            BrokerSyncFeed.CASH,
            BrokerSyncFeed.TRADING,
            BrokerSyncFeed.EQUITY,
            BrokerSyncFeed.MUTUAL_FUNDS
        );
    }

    private BrokerSyncFeedDiagnostic diagnostic(
        BrokerSyncFeedStatus status,
        Integer httpStatus,
        String message
    ) {
        Instant now = Instant.now();
        return new BrokerSyncFeedDiagnostic(
            status,
            message,
            now,
            status == BrokerSyncFeedStatus.SUCCESS ? now : null,
            httpStatus,
            null,
            status == BrokerSyncFeedStatus.SUCCESS ? now : null
        );
    }

    private BrokerIntegrationService service(BrokerReadOnlyClient client) {
        var registry = new BrokerAdapterRegistry(List.of(
            new UpstoxBrokerAdapter(),
            new ZerodhaBrokerAdapter(),
            new AngelOneBrokerAdapter(),
            new DhanBrokerAdapter()
        ));
        return new BrokerIntegrationService(
            client,
            registry,
            new PortfolioCalculationService()
        );
    }
}
