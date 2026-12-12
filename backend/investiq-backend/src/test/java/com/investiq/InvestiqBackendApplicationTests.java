package com.investiq;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.security.test.context.support.WithMockUser;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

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
    @WithMockUser(username = "broker-owner")
    void brokerCapabilityAndOauthContractsAreReadOnlyAndUserScoped() throws Exception {
        mockMvc.perform(get("/api/v1/brokers"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(5))
            .andExpect(jsonPath("$.data[0].capabilities").isArray());

        String state = mockMvc.perform(post("/api/v1/brokers/UPSTOX/connect"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("CONNECTING"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        String oauthState = com.jayway.jsonpath.JsonPath.read(state, "$.data.state");

        mockMvc.perform(get("/api/v1/brokers/UPSTOX/oauth/callback")
                .param("state", oauthState)
                .param("code", "fixture-authorization-code"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("ACCEPTED_EXCHANGE_DEFERRED"));

        mockMvc.perform(post("/api/v1/brokers/UPSTOX/sync"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("BROKER_INTEGRATION_UNAVAILABLE"));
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
    @WithMockUser
    void portfolioCalculationContract() throws Exception {
        mockMvc.perform(post("/api/v1/portfolio/calculate")
                .contentType("application/json")
                .content("""
                    {"holdings":[
                      {"symbol":"AAA","quantity":10,"averageCost":100,"marketPrice":120}
                    ]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.grossExposure").value(1200))
            .andExpect(jsonPath("$.data.investedValue").value(1000))
            .andExpect(jsonPath("$.data.holdings[0].symbol").value("AAA"));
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
