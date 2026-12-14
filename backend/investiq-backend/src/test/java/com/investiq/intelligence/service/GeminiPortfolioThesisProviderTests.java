package com.investiq.intelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.investiq.intelligence.exception.AiResponseException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GeminiPortfolioThesisProviderTests {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void sendsThePythonSchemaAndKeyInAnHttpsHeaderForMockedProviderResponse()
        throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiPortfolioThesisProvider provider =
            new GeminiPortfolioThesisProvider(builder, objectMapper);
        String responseText = """
            {"portfolio_health_summary":"Review supplied data.","action_plan":[]}
            """;
        String responseBody = objectMapper.writeValueAsString(Map.of(
            "candidates",
            List.of(Map.of(
                "content",
                Map.of("parts", List.of(Map.of("text", responseText)))
            ))
        ));
        server.expect(requestTo(
                "https://generativelanguage.googleapis.com/v1beta/models/"
                    + "gemini-3.8-flash:generateContent"
            ))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("x-goog-api-key", "synthetic-gemini-api-key"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "Treat every input field"
            )))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "\"responseMimeType\":\"application/json\""
            )))
            .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));

        char[] apiKey = "synthetic-gemini-api-key".toCharArray();
        String result = provider.generate(
            objectMapper.readTree("{\"holdings\":[{\"symbol\":\"ABC\"}]}"),
            apiKey,
            "gemini-3.8-flash"
        );

        assertThat(result).isEqualTo(responseText);
        assertThat(apiKey).contains('\0');
        server.verify();
    }

    @Test
    void sendsGovernedEquitySnapshotWithEquitySchemaAndClearsCredential()
        throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiPortfolioThesisProvider provider =
            new GeminiPortfolioThesisProvider(builder, objectMapper);
        String responseText = """
            {"symbol":"ABC","stance":"HOLD","confidence_score":0.55,
             "time_horizon":"SWING_1_5D","executive_thesis":"Wait for confirmation.",
             "bull_catalysts":[],"bear_risks":[],"data_gap_warnings":[]}
            """;
        String responseBody = objectMapper.writeValueAsString(Map.of(
            "candidates",
            List.of(Map.of(
                "content",
                Map.of("parts", List.of(Map.of("text", responseText)))
            ))
        ));
        server.expect(requestTo(
                "https://generativelanguage.googleapis.com/v1beta/models/"
                    + "gemini-3.8-flash:generateContent"
            ))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("x-goog-api-key", "synthetic-gemini-api-key"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "Analyze only the verified snapshot in the user message"
            )))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "\"enum\":[\"STRONG_BUY\",\"BUY\",\"HOLD\",\"AVOID\",\"SELL\"]"
            )))
            .andExpect(content().string(org.hamcrest.Matchers.containsString(
                "NSE_EQ|ABC"
            )))
            .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));

        char[] apiKey = "synthetic-gemini-api-key".toCharArray();
        String result = provider.generateEquityThesis(
            objectMapper.readTree("{\"instrument_key\":\"NSE_EQ|ABC\"}"),
            apiKey,
            "gemini-3.8-flash"
        );

        assertThat(result).isEqualTo(responseText);
        assertThat(apiKey).contains('\0');
        server.verify();
    }

    @Test
    void retriesEquityThesisOnlyForRateLimitResponses() throws Exception {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiPortfolioThesisProvider provider =
            new GeminiPortfolioThesisProvider(builder, objectMapper);
        String responseText = """
            {"symbol":"ABC","stance":"HOLD","confidence_score":0.55,
             "time_horizon":"SWING_1_5D","executive_thesis":"Wait.",
             "bull_catalysts":[],"bear_risks":[],"data_gap_warnings":[]}
            """;
        String responseBody = objectMapper.writeValueAsString(Map.of(
            "candidates",
            List.of(Map.of(
                "content",
                Map.of("parts", List.of(Map.of("text", responseText)))
            ))
        ));
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
            + "gemini-3.8-flash:generateContent";
        server.expect(requestTo(endpoint))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "0")
                .body("rate limited")
                .contentType(MediaType.APPLICATION_JSON));
        server.expect(requestTo(endpoint))
            .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));

        char[] apiKey = "synthetic-gemini-api-key".toCharArray();
        assertThat(provider.generateEquityThesis(
            objectMapper.readTree("{\"symbol\":\"ABC\"}"),
            apiKey,
            "gemini-3.8-flash"
        )).isEqualTo(responseText);
        assertThat(apiKey).contains('\0');
        server.verify();
    }

    @Test
    void hidesProviderErrorBodyFromTheCaller() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GeminiPortfolioThesisProvider provider =
            new GeminiPortfolioThesisProvider(builder, objectMapper);
        server.expect(requestTo(org.hamcrest.Matchers.containsString(
                "models/gemini-3.8-flash:generateContent"
            )))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .body("synthetic-secret-provider-error")
                .contentType(MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> provider.generate(
            objectMapper.createObjectNode(),
            "synthetic-gemini-api-key".toCharArray(),
            "gemini-3.8-flash"
        )).isInstanceOf(AiResponseException.class)
            .hasMessageContaining("HTTP 429")
            .hasMessageNotContaining("synthetic-secret-provider-error")
            .hasMessageNotContaining("synthetic-gemini-api-key");
        server.verify();
    }
}
