package com.investiq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest
@AutoConfigureMockMvc
class InvestiqBackendApplicationTests {
    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void contextLoads() {
        assertThat(applicationContext).isNotNull();
    }

    @Test
    void protectedApiRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/foundation/status"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void protectedActuatorRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void brokerApiRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/brokers"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void brokerConfigurationStatusIsSafeAndOwnerScoped() throws Exception {
        mockMvc.perform(localUserRequest(get("/api/v1/brokers/configuration")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].configured").value(false))
            .andExpect(jsonPath("$.data[0].credentialStorageAvailable").exists())
            .andExpect(jsonPath("$.data[0].credentials").doesNotExist());
    }

    @Test
    void brokerConfigurationWriteRequiresExplicitConsent() throws Exception {
        mockMvc.perform(localUserRequest(put("/api/v1/brokers/UPSTOX/configuration"))
                .with(csrf())
                .contentType("application/json")
                .content("""
                    {
                      "consentToStoreCredentials": false,
                      "credentials": {
                        "api_key": "synthetic-key",
                        "api_secret": "synthetic-secret"
                      }
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("BROKER_CONFIGURATION_INVALID"));
    }

    @Test
    void approvedLocalBrowserOriginCanAuthenticateWithoutCredentials() throws Exception {
        mockMvc.perform(get("/api/v1/auth/session")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080")
                .header("Origin", "http://localhost:4200"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.authenticated").value(true))
            .andExpect(jsonPath("$.data.mode").value("local"))
            .andExpect(jsonPath("$.data.storageScope").value("local"))
            .andExpect(header().doesNotExist("Set-Cookie"));

        mockMvc.perform(get("/api/v1/market-data/status")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080")
                .header("Origin", "http://localhost:4200"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.mode").value("MOCK"));
    }

    @Test
    void localAuthenticationRejectsNonLoopbackClientsAndUntrustedHosts() throws Exception {
        mockMvc.perform(get("/api/v1/auth/session")
                .with(request -> {
                    request.setRemoteAddr("192.0.2.10");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080")
                .header("Origin", "http://localhost:4200"))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/auth/session")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("attacker.example");
                    return request;
                })
                .header("Host", "attacker.example")
                .header("Origin", "http://localhost:4200"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void localAuthenticationRejectsUntrustedBrowserOrigins() throws Exception {
        mockMvc.perform(get("/api/v1/auth/session")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080")
                .header("Origin", "https://attacker.example"))
            .andExpect(status().isForbidden());
    }

    @Test
    void localBrowserAllowsApprovedJsonPreflight() throws Exception {
        mockMvc.perform(options("/api/v1/portfolio/calculate")
                .header("Origin", "http://localhost:4200")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "content-type"))
            .andExpect(status().isOk())
            .andExpect(header().string(
                "Access-Control-Allow-Origin",
                "http://localhost:4200"
            ))
            .andExpect(header().string(
                "Access-Control-Allow-Methods",
                containsString("POST")
            ));
    }

    @Test
    void brokerCapabilitiesExposeOnlyConfiguredConnectionStatus() throws Exception {
        mockMvc.perform(localUserRequest(get("/api/v1/brokers")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(5))
            .andExpect(jsonPath("$.data[0].capabilities").isArray())
            .andExpect(jsonPath("$.data[0].connectionStatus").value("NOT_CONFIGURED"));

        mockMvc.perform(localUserRequest(post("/api/v1/brokers/UPSTOX/connect"))
                .contentType("application/json")
                .content("{}"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(localUserRequest(post("/api/v1/brokers/UPSTOX/connect"))
                .contentType("application/json")
                .content("{\"consentToStoreCredentials\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("NOT_CONFIGURED"))
            .andExpect(jsonPath("$.data.authorizationUrl").doesNotExist());

        mockMvc.perform(localUserRequest(get("/api/v1/brokers/UPSTOX/oauth/callback"))
                .param("state", "unmatched-state")
                .param("code", "fixture-authorization-code"))
            .andExpect(status().isSeeOther())
            .andExpect(header().string("Location", containsString("/dashboard?broker=UPSTOX")))
            .andExpect(header().string("Location", containsString("brokerConnection=error")));

        mockMvc.perform(localUserRequest(post("/api/v1/brokers/UPSTOX/sync")))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("BROKER_CREDENTIALS_UNAVAILABLE"));
    }

    @Test
    void loopbackProviderCallbackRequiresStateWhenOriginIsAbsent() throws Exception {
        mockMvc.perform(get("/api/v1/brokers/UPSTOX/oauth/callback")
                .param("state", "unmatched-state")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080"))
            .andExpect(status().isSeeOther());

        mockMvc.perform(get("/api/v1/brokers/UPSTOX/oauth/callback")
                .with(request -> {
                    request.setRemoteAddr("127.0.0.1");
                    request.setServerName("127.0.0.1");
                    return request;
                })
                .header("Host", "127.0.0.1:8080"))
            .andExpect(status().isUnauthorized());
    }

    private MockHttpServletRequestBuilder localUserRequest(
        MockHttpServletRequestBuilder request
    ) {
        return request
            .with(SecurityMockMvcRequestPostProcessors.authentication(
                new PreAuthenticatedAuthenticationToken(
                    "local-user",
                    "local-user",
                    AuthorityUtils.createAuthorityList("ROLE_USER")
                )
            ))
            .with(mockRequest -> {
                mockRequest.setRemoteAddr("127.0.0.1");
                return mockRequest;
            })
            .header("Host", "127.0.0.1:8080")
            .header("Origin", "http://localhost:4200");
    }

    @Test
    @WithMockUser
    void equityScannerContract() throws Exception {
        mockMvc.perform(post("/api/v1/equities/scanner/results")
                .contentType("application/json")
                .content("""
                    {
                      "filters": {
                        "minimumPrice": 20,
                        "maximumPrice": 5000,
                        "minimumRsi": 35,
                        "maximumRsi": 70,
                        "minimumAverageVolume": 100000,
                        "requireAboveSma50": true,
                        "minimumRelativeVolume": 0,
                        "minimumAtrPct": 0
                      },
                      "rows": [{
                        "ticker": "ABC",
                        "instrumentKey": "NSE_EQ|ABC",
                        "recommendation": "BUY",
                        "price": 100,
                        "rsi14": 60,
                        "averageVolume20": 150000,
                        "relativeVolume": 1.2,
                        "atrPct": 2,
                        "sma50": 90,
                        "positiveSignals": 12,
                        "signalScore": 12,
                        "passesFilters": true
                      }]
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.results[0].ticker").value("ABC"))
            .andExpect(jsonPath("$.data.results[0].passesFilters").value(true));
    }

    @Test
    @WithMockUser
    void equityScannerPipelineContract() throws Exception {
        mockMvc.perform(post("/api/v1/equities/scanner/pipeline")
                .contentType("application/json")
                .content("""
                    {
                      "universe": [],
                      "quotes": {},
                      "features": {},
                      "fundamentals": {},
                      "enrichment": {},
                      "theses": {}
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.stages").isArray())
            .andExpect(jsonPath("$.data.stages[0].status").value("FAILED"));
    }

    @Test
    @WithMockUser
    void riskAssessmentContract() throws Exception {
        mockMvc.perform(post("/api/v1/risk/assess")
                .contentType("application/json")
                .content("""
                    {
                      "now": "2026-10-05T10:30:00+05:30",
                      "realizedDailyLossPct": -3.1,
                      "activePositionsCount": 0,
                      "cashBalance": 50000,
                      "maxAllocationPct": 100,
                      "enabledRules": [1,2,3,4,5,6],
                      "sectorHoldings": [],
                      "candidates": [{
                        "ticker": "TCS",
                        "entryPrice": 1000,
                        "targetPrice": 1200,
                        "confidenceScore": 85,
                        "sector": "Information Technology"
                      }],
                      "allowedTickers": []
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.guardrailStatus").value("BLOCKED"));
    }

    @Test
    @WithMockUser
    void tradingResearchContract() throws Exception {
        mockMvc.perform(post("/api/v1/trading/research")
                .contentType("application/json")
                .content("""
                    {
                      "ticker": "reliance",
                      "currentPrice": 110,
                      "entryPrice": 100,
                      "targetPrice": 120,
                      "stopLoss": 90,
                      "suppliedRiskRewardRatio": 999,
                      "confidenceScore": 80,
                      "holdingPeriod": "2-6 weeks",
                      "allocatableCash": 250
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.ticker").value("RELIANCE"))
            .andExpect(jsonPath("$.data.riskRewardRatio").value(2))
            .andExpect(jsonPath("$.data.quantity").value(2));
    }

    @Test
    void intelligenceApiRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/intelligence/analyze")
                .contentType("application/json")
                .content("""
                    {"analysisType":"PORTFOLIO_REVIEW"}
                    """))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void intelligenceReturnsOnlyFixtureBackedNormalizedAnalysis() throws Exception {
        mockMvc.perform(post("/api/v1/intelligence/analyze")
                .contentType("application/json")
                .content("""
                    {
                      "analysisType": "PORTFOLIO_REVIEW",
                      "livePrices": {"RELIANCE": 110, "TCS": 105},
                      "candidateTickers": ["RELIANCE"]
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.provider").value("Python parity fixture"))
            .andExpect(jsonPath("$.data.result.analysis").value(
                "review\n\n2 recommendation(s) were excluded because they were "
                    + "duplicate or lacked a supported authenticated live quote."
            ))
            .andExpect(jsonPath("$.data.result.assessment.sentiment").value("cautious"))
            .andExpect(jsonPath("$.data.result.cash_deployment_list[0].Ticker")
                .value("RELIANCE"))
            .andExpect(jsonPath("$.data.result.cash_deployment_list[0].Sector")
                .value("Energy"))
            .andExpect(jsonPath("$.data.validationWarnings[0]").value(
                "2 recommendation(s) were excluded because they were duplicate "
                    + "or lacked a supported authenticated live quote."
            ));
    }

    @Test
    void mutualFundApiRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/mutual-funds/valuation")
                .contentType("application/json")
                .content("{\"holdings\":[]}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void mutualFundValuationContractPreservesNavInputsAndCalculatesReturns()
        throws Exception {
        mockMvc.perform(post("/api/v1/mutual-funds/valuation")
                .contentType("application/json")
                .content("""
                    {"holdings":[{
                      "fund":"Index fund",
                      "units":2,
                      "averageNav":100,
                      "latestNav":110
                    }]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.investedValue").value(200))
            .andExpect(jsonPath("$.data.currentValue").value(220))
            .andExpect(jsonPath("$.data.profitLoss").value(20))
            .andExpect(jsonPath("$.data.returnPercentage").value(10))
            .andExpect(jsonPath("$.data.holdings[0].folio").value(""))
            .andExpect(jsonPath("$.data.holdings[0].navDate").value(""));
    }

    @Test
    @WithMockUser
    void mutualFundValuationRejectsMissingNav() throws Exception {
        mockMvc.perform(post("/api/v1/mutual-funds/valuation")
                .contentType("application/json")
                .content("""
                    {"holdings":[{
                      "fund":"Index fund",
                      "units":2,
                      "averageNav":100
                    }]}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("MUTUAL_FUND_VALIDATION_ERROR"))
            .andExpect(jsonPath("$.message").value(
                "The CSV contains invalid units, cost NAV, or latest NAV."
            ));
    }

    @Test
    void notificationAndSettingsApisRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/notifications/configuration"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/settings/preferences/validate")
                .contentType("application/json")
                .content("""
                    {
                      "inAppMarketExitAlertsEnabled": true,
                      "emailAlertsEnabled": false,
                      "whatsappAlertsEnabled": false
                    }
                    """))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void notificationConfigurationKeepsExternalChannelsDisabled() throws Exception {
        mockMvc.perform(get("/api/v1/notifications/configuration"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.channels[0].status").value("LOCAL_ONLY"))
            .andExpect(jsonPath("$.data.channels[1].status").value("DISABLED"))
            .andExpect(jsonPath("$.data.channels[2].status").value("DISABLED"));
    }

    @Test
    @WithMockUser
    void marketExitEvaluationPreservesStrictThreeAtrBoundary() throws Exception {
        mockMvc.perform(post("/api/v1/notifications/market-exit/evaluate")
                .contentType("application/json")
                .content("""
                    {
                      "ticker": "abc",
                      "previousHighWater": 100,
                      "lastTradedPrice": 70,
                      "dailyAtr": 10
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.ticker").value("ABC"))
            .andExpect(jsonPath("$.data.highWaterPrice").value(100))
            .andExpect(jsonPath("$.data.riskBoundary").value(70))
            .andExpect(jsonPath("$.data.alertTriggered").value(false))
            .andExpect(jsonPath("$.data.deliveryStatus").value("NOT_APPLICABLE"));

        mockMvc.perform(post("/api/v1/notifications/market-exit/evaluate")
                .contentType("application/json")
                .content("""
                    {
                      "ticker": "abc",
                      "previousHighWater": 100,
                      "lastTradedPrice": 69.99,
                      "dailyAtr": 10
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.alertTriggered").value(true))
            .andExpect(jsonPath("$.data.deliveryStatus").value("NOT_SENT"));
    }

    @Test
    @WithMockUser
    void settingsPreferencesRequireAllBooleanFields() throws Exception {
        mockMvc.perform(post("/api/v1/settings/preferences/validate")
                .contentType("application/json")
                .content("""
                    {
                      "inAppMarketExitAlertsEnabled": true,
                      "emailAlertsEnabled": false
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void marketDataAndJobStatusApisRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/market-data/status"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/scheduling/jobs"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void marketDataContractsReturnFixtureOnlyNormalizedValues() throws Exception {
        mockMvc.perform(get("/api/v1/market-data/status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.mode").value("MOCK"))
            .andExpect(jsonPath("$.data.available").value(true))
            .andExpect(jsonPath("$.data.metadata.freshness").value("FRESH"))
            .andExpect(jsonPath("$.data.marketHours.timezone").value("Asia/Kolkata"))
            .andExpect(jsonPath("$.data.marketHours.marketOpenTime").value("09:15:00"));

        mockMvc.perform(get("/api/v1/market-data/quotes")
                .param("instrumentKey", "NSE_EQ|TEST000001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.data.instrumentKey").value("NSE_EQ|TEST000001"))
            .andExpect(jsonPath("$.data.data.lastPrice").value(101.5))
            .andExpect(jsonPath("$.data.data.bidAskSpreadPercentage").value(0.9901))
            .andExpect(jsonPath("$.data.data.openInterest").value(0));

        mockMvc.perform(get("/api/v1/market-data/candles")
                .param("instrumentKey", "NSE_EQ|TEST000001"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.data.length()").value(2))
            .andExpect(jsonPath("$.data.data[0].tradeDate").value("2026-12-10"))
            .andExpect(jsonPath("$.data.data[1].tradeDate").value("2026-12-11"));
    }

    @Test
    @WithMockUser
    void javaSchedulingStatusIsReadOnlyAndDisabledByDefault() throws Exception {
        mockMvc.perform(get("/api/v1/scheduling/jobs"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].jobKey"
            ).value(contains("market-data-refresh")))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].enabled"
            ).value(contains(false)))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].state"
            ).value(contains("DISABLED")))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].maxAttempts"
            ).value(contains(3)))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].overlapPreventionEnabled"
            ).value(contains(true)))
            .andExpect(jsonPath(
                "$.data.jobs[?(@.jobKey == 'market-data-refresh')].idempotencyEnabled"
            ).value(contains(true)));
    }

    @Test
    @WithMockUser
    void portfolioCalculationContract() throws Exception {
        mockMvc.perform(post("/api/v1/portfolio/calculate")
                .contentType("application/json")
                .content("""
                    {"holdings":[
                      {
                        "symbol":"AAA","quantity":10,"averageCost":100,"marketPrice":120,
                        "enrichment":{
                          "instrumentKey":"NSE_EQ|AAA",
                          "researchStatus":"VERIFIED",
                          "enrichmentJson":"{\\"derivatives\\":{\\"pcr\\":0.9}}",
                          "details":{
                            "features":{"atr_14":2.5},
                            "fundamentals":{"values":{"roe":15.5}},
                            "stage3Enrichment":{"derivatives":{"pcr":0.9}}
                          }
                        }
                      }
                    ]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.grossExposure").value(1200))
            .andExpect(jsonPath("$.data.investedValue").value(1000))
            .andExpect(jsonPath("$.data.holdings[0].symbol").value("AAA"))
            .andExpect(jsonPath("$.data.holdings[0].enrichment.details.features.atr_14").value(2.5))
            .andExpect(jsonPath("$.data.holdings[0].enrichment.details.fundamentals.values.roe").value(15.5))
            .andExpect(jsonPath("$.data.holdings[0].enrichment.details.stage3Enrichment.derivatives.pcr")
                .value(0.9));
    }

    @Test
    @WithMockUser
    void portfolioRejectsInvalidSymbol() throws Exception {
        mockMvc.perform(post("/api/v1/portfolio/calculate")
                .contentType("application/json")
                .content("""
                    {"holdings":[
                      {"symbol":" ","quantity":10,"averageCost":100,"marketPrice":120}
                    ]}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }
}
