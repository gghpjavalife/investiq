package com.investiq.security;

import com.investiq.InvestiqBackendApplication;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

public final class MockBffTestApplication {
    private MockBffTestApplication() {
    }

    public static void main(String[] args) throws Exception {
        LoopbackMockOidcProvider provider = new LoopbackMockOidcProvider();
        provider.start();
        Map<String, Object> properties = testProperties(provider);
        SpringApplication application = new SpringApplication(InvestiqBackendApplication.class);
        application.setAdditionalProfiles("shared", "test");
        application.addInitializers(context -> context.getEnvironment()
            .getPropertySources()
            .addFirst(new MapPropertySource("loopback-bff-test", properties)));

        ConfigurableApplicationContext context;
        try {
            context = application.run();
        } catch (RuntimeException exception) {
            provider.close();
            throw exception;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            context.close();
            provider.close();
        }, "investiq-mock-bff-shutdown"));
        System.out.println("Loopback mock OIDC issuer: " + provider.issuer());
        System.out.println(
            "Shared-mode BFF test app: http://127.0.0.1:"
                + System.getProperty("investiq.e2e.bff-port", "8080")
        );
    }

    private static Map<String, Object> testProperties(LoopbackMockOidcProvider provider) {
        String bffPort = System.getProperty("investiq.e2e.bff-port", "8080");
        String frontendPort = System.getProperty("investiq.e2e.frontend-port", "4200");
        String frontendUrl = "http://127.0.0.1:" + frontendPort;
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("server.address", "127.0.0.1");
        properties.put("server.port", bffPort);
        properties.put("server.servlet.session.cookie.name", "INVESTIQSESSION");
        properties.put("server.servlet.session.cookie.secure", "true");
        properties.put("server.servlet.session.cookie.http-only", "true");
        properties.put("server.servlet.session.cookie.same-site", "Lax");
        properties.put("investiq.security.mode", "oidc");
        properties.put("investiq.security.oidc-enabled", "true");
        properties.put("investiq.security.mock-oidc-enabled", "true");
        properties.put("investiq.security.allowed-origins[0]", frontendUrl);
        properties.put("investiq.security.frontend-url", frontendUrl);
        properties.put(
            "spring.security.oauth2.resourceserver.jwt.issuer-uri",
            provider.issuer()
        );
        properties.put(
            "spring.security.oauth2.resourceserver.jwt.audiences[0]",
            "investiq-test-api"
        );
        properties.put(
            "spring.security.oauth2.client.registration.investiq.client-id",
            provider.clientId()
        );
        properties.put(
            "spring.security.oauth2.client.registration.investiq.client-secret",
            provider.clientSecret()
        );
        properties.put(
            "spring.security.oauth2.client.registration.investiq.redirect-uri",
            "http://127.0.0.1:" + bffPort + "/login/oauth2/code/investiq"
        );
        properties.put(
            "spring.security.oauth2.client.provider.investiq.issuer-uri",
            provider.issuer()
        );
        return properties;
    }
}
