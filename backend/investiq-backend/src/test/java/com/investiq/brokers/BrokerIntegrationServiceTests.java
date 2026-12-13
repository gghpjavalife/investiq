package com.investiq.brokers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerReadOnlySnapshot;
import com.investiq.brokers.service.AngelOneBrokerAdapter;
import com.investiq.brokers.service.BrokerAdapterRegistry;
import com.investiq.brokers.service.BrokerIntegrationService;
import com.investiq.brokers.service.BrokerReadOnlyClient;
import com.investiq.brokers.service.CustomBrokerAdapter;
import com.investiq.brokers.service.DhanBrokerAdapter;
import com.investiq.brokers.service.UpstoxBrokerAdapter;
import com.investiq.brokers.service.ZerodhaBrokerAdapter;
import com.investiq.portfolio.service.PortfolioCalculationService;
import com.investiq.security.AuthenticatedOwnerResolver;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

class BrokerIntegrationServiceTests {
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
            fetchedAt
        ));
        var registry = new BrokerAdapterRegistry(List.of(
            new UpstoxBrokerAdapter(),
            new ZerodhaBrokerAdapter(),
            new AngelOneBrokerAdapter(),
            new DhanBrokerAdapter(),
            new CustomBrokerAdapter()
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
        assertThat(result.portfolio().holdings()).hasSize(2);
        assertThat(result.portfolio().holdings().get(1).assetType()).isEqualTo("Trading");
        assertThat(result.fetchedAt()).isEqualTo(fetchedAt);
    }
}
