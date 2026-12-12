package com.investiq.security;

import java.util.List;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
public class SecurityConfig {
    private final List<String> allowedOrigins;
    private final Environment environment;

    public SecurityConfig(Environment environment) {
        this.environment = environment;
        this.allowedOrigins = Binder.get(environment)
            .bind("investiq.security.allowed-origins", Bindable.listOf(String.class))
            .orElse(List.of());
    }

    @Bean
    @Profile("local")
    SecurityFilterChain localSecurityFilterChain(HttpSecurity http) throws Exception {
        return buildFilterChain(http)
            .addFilterBefore(
                new LocalLoopbackAuthenticationFilter(allowedOrigins),
                AnonymousAuthenticationFilter.class
            )
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .build();
    }

    @Bean
    @Profile("shared")
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain nonBrowserJwtFilterChain(HttpSecurity http) throws Exception {
        return http
            .securityMatcher("/api/non-browser/**")
            .cors(Customizer.withDefaults())
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()))
            .build();
    }

    @Bean
    @Profile("shared")
    @org.springframework.core.annotation.Order(2)
    SecurityFilterChain sharedBrowserSecurityFilterChain(
        HttpSecurity http,
        OidcSessionLifecycle sessionLifecycle,
        OAuth2AuthorizationRequestResolver authorizationRequestResolver,
        @org.springframework.beans.factory.annotation.Value("${investiq.security.frontend-url}")
        String frontendUrl
    ) throws Exception {
        String failureUrl = frontendUrl + "?auth=failed";
        return http
            .cors(Customizer.withDefaults())
            .csrf(Customizer.withDefaults())
            .sessionManagement(session -> session
                .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                .sessionFixation(fixation -> fixation.migrateSession()))
            .addFilterBefore(
                sessionLifecycle.absoluteTimeoutFilter(),
                AnonymousAuthenticationFilter.class
            )
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/error", "/oauth2/**", "/login/**").permitAll()
                .requestMatchers(
                    "/api/v1/auth/session",
                    "/api/v1/auth/csrf"
                ).permitAll()
                .requestMatchers("/actuator/**", "/api/**").authenticated()
                .anyRequest().denyAll())
            .exceptionHandling(exceptions -> exceptions
                .defaultAuthenticationEntryPointFor(
                    new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                    PathPatternRequestMatcher.withDefaults().matcher("/api/**")
                )
                .defaultAuthenticationEntryPointFor(
                    new LoginUrlAuthenticationEntryPoint("/oauth2/authorization/investiq"),
                    PathPatternRequestMatcher.withDefaults().matcher("/**")
                ))
            .oauth2Login(login -> login
                .authorizationEndpoint(endpoint -> endpoint
                    .authorizationRequestResolver(authorizationRequestResolver))
                .successHandler(oidcAuthenticationSuccessHandler(
                    frontendUrl,
                    sessionLifecycle
                ))
                .failureHandler((request, response, exception) ->
                    response.sendRedirect(failureUrl)))
            .oauth2Client(Customizer.withDefaults())
            .logout(logout -> logout
                .logoutUrl("/api/v1/auth/logout")
                .invalidateHttpSession(true)
                .clearAuthentication(true)
                .deleteCookies("INVESTIQSESSION")
                .logoutSuccessHandler((request, response, authentication) ->
                    response.setStatus(HttpStatus.NO_CONTENT.value())))
            .build();
    }

    private AuthenticationSuccessHandler oidcAuthenticationSuccessHandler(
        String frontendUrl,
        OidcSessionLifecycle sessionLifecycle
    ) {
        SavedRequestAwareAuthenticationSuccessHandler delegate =
            new SavedRequestAwareAuthenticationSuccessHandler();
        delegate.setDefaultTargetUrl(frontendUrl);
        delegate.setAlwaysUseDefaultTargetUrl(true);
        return (request, response, authentication) -> {
            sessionLifecycle.markAuthenticated(request);
            delegate.onAuthenticationSuccess(request, response, authentication);
        };
    }

    @Bean
    @Profile("shared")
    OAuth2AuthorizationRequestResolver oidcAuthorizationRequestResolver(
        ClientRegistrationRepository clientRegistrationRepository
    ) {
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository,
            "/oauth2/authorization"
        );
        resolver.setAuthorizationRequestCustomizer(
            OAuth2AuthorizationRequestCustomizers.withPkce()
        );
        return resolver;
    }

    private HttpSecurity buildFilterChain(HttpSecurity http) throws Exception {
        return http
            .cors(Customizer.withDefaults())
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/error").permitAll()
                .requestMatchers("/actuator/**").authenticated()
                .requestMatchers("/api/**").authenticated()
                .anyRequest().denyAll());
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        boolean shared = environment.acceptsProfiles(org.springframework.core.env.Profiles.of("shared"));
        CorsConfiguration browser = configuration(
            true,
            shared
                ? List.of("Content-Type", "Accept", "X-CSRF-TOKEN")
                : List.of("Authorization", "Content-Type", "Accept")
        );
        if (shared) {
            source.registerCorsConfiguration(
                "/api/non-browser/**",
                configuration(false, List.of("Authorization", "Content-Type", "Accept"))
            );
        }
        source.registerCorsConfiguration("/api/**", browser);
        return source;
    }

    private CorsConfiguration configuration(
        boolean allowCredentials,
        List<String> allowedHeaders
    ) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(allowedHeaders);
        configuration.setExposedHeaders(List.of("X-Correlation-ID"));
        configuration.setAllowCredentials(allowCredentials);
        configuration.setMaxAge(3600L);
        return configuration;
    }
}
