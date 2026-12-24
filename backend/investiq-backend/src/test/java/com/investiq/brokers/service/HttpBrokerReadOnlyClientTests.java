package com.investiq.brokers.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.investiq.brokers.model.BrokerId;
import com.investiq.brokers.model.BrokerSyncFeed;
import com.investiq.brokers.model.BrokerSyncFeedStatus;
import com.investiq.security.AuthenticatedOwnerResolver;
import com.investiq.security.VerifiedOwnerScope;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class HttpBrokerReadOnlyClientTests {
    private BrokerOAuthProperties properties;
    private MockRestServiceServer server;
    private BrokerOAuthService oauth;
    private HttpBrokerReadOnlyClient client;
    private VerifiedOwnerScope owner;
    private char[] token;

    @BeforeEach
    void setUp() {
        properties = new BrokerOAuthProperties();
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        oauth = mock(BrokerOAuthService.class);
        owner = new AuthenticatedOwnerResolver("local").resolveScope(
            new PreAuthenticatedAuthenticationToken(
                "local-user", "", AuthorityUtils.NO_AUTHORITIES
            )
        );
        token = "synthetic-access-token".toCharArray();
        client = new HttpBrokerReadOnlyClient(builder.build(), properties, oauth);
    }

    @Test
    void upstoxFetchesReadOnlyDataAndRefreshesEquityHoldingPrices() {
        properties.getUpstox().setApiBaseUri("https://mock.upstox/v2");
        when(oauth.accessToken(owner, BrokerId.UPSTOX)).thenReturn(token);
        server.expect(requestTo("https://mock.upstox/v2/user/get-funds-and-margin?api_version=2.0&segment=SEC"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer synthetic-access-token"))
            .andRespond(withSuccess(
                "{\"data\":{\"equity\":{\"available_margin\":50}}}",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/short-term-positions?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/long-term-holdings?api_version=2.0"))
            .andRespond(withSuccess(
                """
                    {"data":[{"trading_symbol":"ABC","instrument_token":" nse_eq:ine000a01000 ",
                    "quantity":2,"average_price":10,"last_price":11}]}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo(
            "https://mock.upstox/v3/market-quote/ltp?instrument_key=NSE_EQ%7CINE000A01000"
        ))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer synthetic-access-token"))
            .andExpect(header("Content-Type", "application/json"))
            .andExpect(header("Accept", "application/json"))
            .andRespond(withSuccess(
                """
                    {"data":{"NSE_EQ:ABC":{"last_price":12,
                    "instrument_token":" nse_eq:ine000a01000 "}}}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.upstox/v2/mf/holdings"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer synthetic-access-token"))
            .andRespond(withSuccess(
                """
                    {"status":"success","data":[{"instrument_key":"INF200K01T51",
                    "folio":"3108290884","fund":"SBI SMALL CAP FUND - DIRECT PLAN - GROWTH",
                    "pnl":-703.68,"quantity":110.123456789012345678,
                    "average_price":181.80000001,"last_price":175.43,
                    "last_price_date":"2026-03-06","pledged_quantity":0}]}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.upstox/v2/user/profile?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":{\"user_name\":\"Synthetic user\",\"user_id\":\"synthetic-1\"}}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.UPSTOX);
        Map<?, ?> holding = (Map<?, ?>) ((List<?>) ((Map<?, ?>) result.holdings()).get("data")).getFirst();
        Map<?, ?> mutualFund = (Map<?, ?>) ((List<?>) (
            (Map<?, ?>) result.mutualFunds()
        ).get("data")).getFirst();

        assertThat(holding.get("last_price")).isEqualTo(12);
        assertThat(mutualFund.get("quantity"))
            .isEqualTo(new java.math.BigDecimal("110.123456789012345678"));
        assertThat(mutualFund.get("average_price"))
            .isEqualTo(new java.math.BigDecimal("181.80000001"));
        assertThat(result.accountIdentity().displayName()).isEqualTo("Synthetic user");
        assertThat(result.accountIdentity().identifier()).isEqualTo("synthetic-1");
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.EQUITY).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(token).containsOnly('\0');
        server.verify();
    }

    @Test
    void upstoxTreatsAnEmptyMutualFundResponseAsSuccessful() {
        properties.getUpstox().setApiBaseUri("https://mock.upstox/v2");
        when(oauth.accessToken(owner, BrokerId.UPSTOX)).thenReturn(token);
        server.expect(requestTo("https://mock.upstox/v2/user/get-funds-and-margin?api_version=2.0&segment=SEC"))
            .andRespond(withSuccess("{\"data\":{\"equity\":{\"available_margin\":50}}}",
                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/short-term-positions?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/long-term-holdings?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/mf/holdings"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(
                "{\"status\":\"success\",\"data\":[]}",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.upstox/v2/user/profile?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":{\"user_name\":\"Synthetic user\",\"user_id\":\"synthetic-1\"}}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.UPSTOX);

        assertThat(result.mutualFunds()).isEqualTo(Map.of(
            "status", "success",
            "data", List.of()
        ));
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        server.verify();
    }

    @Test
    void zerodhaUsesItsTokenHeaderAndOnlyReadEndpoints() {
        properties.getZerodha().setClientId("synthetic-client");
        properties.getZerodha().setApiBaseUri("https://mock.kite");
        when(oauth.accessToken(owner, BrokerId.ZERODHA)).thenReturn(token);
        server.expect(requestTo("https://mock.kite/user/margins/equity"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "token synthetic-client:synthetic-access-token"))
            .andExpect(header("X-Kite-Version", "3"))
            .andRespond(withSuccess(
                "{\"data\":{\"available\":{\"cash\":20}}}",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.kite/portfolio/positions"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"data\":{\"net\":[]}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.kite/portfolio/holdings"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.kite/user/profile"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(
                "{\"user_name\":\"Synthetic Zerodha\",\"user_id\":\"zerodha-1\"}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.ZERODHA);

        assertThat(result.account()).isNotNull();
        assertThat(result.holdings()).isEqualTo(Map.of("data", List.of()));
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.UNSUPPORTED);
        assertThat(result.accountIdentity().identifier()).isEqualTo("zerodha-1");
        assertThat(token).containsOnly('\0');
        server.verify();
    }

    @Test
    void dhanFetchesNseQuotesForPositionsAndHoldings() {
        properties.getDhan().setClientId("synthetic-client");
        properties.getDhan().setApiBaseUri("https://mock.dhan/v2");
        when(oauth.accessToken(owner, BrokerId.DHAN)).thenReturn(token);
        server.expect(requestTo("https://mock.dhan/v2/fundlimit"))
            .andExpect(header("client-id", "synthetic-client"))
            .andRespond(withSuccess("[{\"availableBalance\":30}]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.dhan/v2/positions"))
            .andRespond(withSuccess(
                "[{\"exchangeSegment\":\"NSE_EQ\",\"tradingSymbol\":\"ABC\","
                    + "\"netQty\":1,\"buyAvg\":10,\"securityId\":\"42\"}]",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.dhan/v2/holdings"))
            .andRespond(withSuccess(
                "[{\"exchangeSegment\":\"NSE_EQ\",\"tradingSymbol\":\"XYZ\","
                    + "\"totalQty\":2,\"avgCostPrice\":5,\"securityId\":\"43\"}]",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.dhan/v2/marketfeed/ltp"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                """
                    {"data":{"NSE_EQ":{"42":{"last_price":11},"43":{"last_price":6}}}}
                    """,
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo("https://mock.dhan/v2/profile"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(
                "{\"dhanClientName\":\"Synthetic Dhan\",\"dhanClientId\":\"dhan-1\"}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.DHAN);
        Map<?, ?> position = (Map<?, ?>) ((List<?>) ((Map<?, ?>) result.positions()).get("data")).getFirst();
        Map<?, ?> holding = (Map<?, ?>) ((List<?>) ((Map<?, ?>) result.holdings()).get("data")).getFirst();

        assertThat(position.get("last_price")).isEqualTo(11);
        assertThat(holding.get("last_price")).isEqualTo(6);
        assertThat(result.accountIdentity().identifier()).isEqualTo("dhan-1");
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.UNSUPPORTED);
        assertThat(token).containsOnly('\0');
        server.verify();
    }

    @Test
    void upstoxKeepsSuccessfulFeedsWhenCashFeedIsRateLimited() {
        properties.getUpstox().setApiBaseUri("https://mock.upstox/v2");
        when(oauth.accessToken(owner, BrokerId.UPSTOX)).thenReturn(token);
        server.expect(requestTo("https://mock.upstox/v2/user/get-funds-and-margin?api_version=2.0&segment=SEC"))
            .andRespond(withStatus(HttpStatus.LOCKED));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/short-term-positions?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/long-term-holdings?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/mf/holdings"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(requestTo("https://mock.upstox/v2/user/profile?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":{\"user_name\":\"Synthetic user\",\"user_id\":\"synthetic-1\"}}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.UPSTOX);

        assertThat(result.account()).isNull();
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).status())
            .isEqualTo(BrokerSyncFeedStatus.ERROR);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).httpStatus())
            .isEqualTo(423);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).completedAt())
            .isAfterOrEqualTo(result.feedDiagnostics().get(BrokerSyncFeed.CASH).attemptedAt());
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.EQUITY).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).status())
            .isEqualTo(BrokerSyncFeedStatus.ERROR);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.MUTUAL_FUNDS).httpStatus())
            .isEqualTo(403);
        assertThat(result.holdings()).isEqualTo(Map.of("data", List.of()));
        assertThat(result.positions()).isEqualTo(Map.of("data", List.of()));
        assertThat(token).containsOnly('\0');
        server.verify();
    }

    @Test
    void upstoxHoldingsHttp400IsAnErrorAndReportsOnlySanitizedDiagnostics() {
        properties.getUpstox().setApiBaseUri("https://mock.upstox/v2");
        when(oauth.accessToken(owner, BrokerId.UPSTOX)).thenReturn(token);
        server.expect(requestTo("https://mock.upstox/v2/user/get-funds-and-margin?api_version=2.0&segment=SEC"))
            .andRespond(withSuccess("{\"data\":{\"equity\":{\"available_margin\":50}}}",
                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/short-term-positions?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/long-term-holdings?api_version=2.0"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Content-Type", "application/json"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"errors\":[{\"errorCode\":\"UDAPI100050\","
                    + "\"message\":\"synthetic-sensitive-error-body\"}]}"));
        server.expect(requestTo("https://mock.upstox/v2/mf/holdings"))
            .andRespond(withSuccess("{\"status\":\"success\",\"data\":[]}",
                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/user/profile?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":{\"user_name\":\"Synthetic user\",\"user_id\":\"synthetic-1\"}}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.UPSTOX);
        var diagnostic = result.feedDiagnostics().get(BrokerSyncFeed.EQUITY);

        assertThat(result.holdings()).isNull();
        assertThat(diagnostic.status()).isEqualTo(BrokerSyncFeedStatus.ERROR);
        assertThat(diagnostic.httpStatus()).isEqualTo(400);
        assertThat(diagnostic.message())
            .contains("/v2/portfolio/long-term-holdings?api_version=2.0")
            .contains("HTTP 400")
            .contains("provider code: UDAPI100050")
            .doesNotContain("synthetic-sensitive-error-body", "synthetic-access-token");
        assertThat(token).containsOnly('\0');
        server.verify();
    }

    @Test
    void upstoxQuoteHttp400DoesNotExposeInstrumentKeysOrProviderBody() {
        properties.getUpstox().setApiBaseUri("https://mock.upstox/v2");
        when(oauth.accessToken(owner, BrokerId.UPSTOX)).thenReturn(token);
        server.expect(requestTo("https://mock.upstox/v2/user/get-funds-and-margin?api_version=2.0&segment=SEC"))
            .andRespond(withSuccess("{\"data\":{\"equity\":{\"available_margin\":50}}}",
                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/short-term-positions?api_version=2.0"))
            .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/portfolio/long-term-holdings?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":[{\"trading_symbol\":\"ABC\","
                    + "\"instrument_token\":\"NSE_EQ|SYNTHETIC-INSTRUMENT\","
                    + "\"quantity\":2,\"average_price\":10,\"last_price\":11}]}",
                MediaType.APPLICATION_JSON
            ));
        server.expect(requestTo(org.hamcrest.Matchers.hasToString(
            org.hamcrest.Matchers.containsString(
                "https://mock.upstox/v3/market-quote/ltp?instrument_key="
            )
        )))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"errors\":[{\"errorCode\":\"UDAPI100051\","
                    + "\"message\":\"synthetic-sensitive-error-body\"}]}"));
        server.expect(requestTo("https://mock.upstox/v2/mf/holdings"))
            .andRespond(withSuccess("{\"status\":\"success\",\"data\":[]}",
                MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock.upstox/v2/user/profile?api_version=2.0"))
            .andRespond(withSuccess(
                "{\"data\":{\"user_name\":\"Synthetic user\",\"user_id\":\"synthetic-1\"}}",
                MediaType.APPLICATION_JSON
            ));

        var result = client.fetch(owner, BrokerId.UPSTOX);
        var diagnostic = result.feedDiagnostics().get(BrokerSyncFeed.EQUITY);

        assertThat(result.holdings()).isNull();
        assertThat(diagnostic.status()).isEqualTo(BrokerSyncFeedStatus.ERROR);
        assertThat(diagnostic.httpStatus()).isEqualTo(400);
        assertThat(diagnostic.message())
            .contains("/v3/market-quote/ltp", "HTTP 400", "provider code: UDAPI100051")
            .doesNotContain("instrument_key", "SYNTHETIC-INSTRUMENT",
                "synthetic-access-token", "synthetic-sensitive-error-body");
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.CASH).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(result.feedDiagnostics().get(BrokerSyncFeed.TRADING).status())
            .isEqualTo(BrokerSyncFeedStatus.SUCCESS);
        assertThat(token).containsOnly('\0');
        server.verify();
    }
}
