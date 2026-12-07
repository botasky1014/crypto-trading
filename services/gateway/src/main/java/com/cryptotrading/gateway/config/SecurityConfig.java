package com.cryptotrading.gateway.config;

import com.cryptotrading.common.web.security.KeycloakJwtAuthenticationConverter;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;

/**
 * The gateway checks the Keycloak JWT before routing (design.md 8.2); services check it again. The
 * token is not exchanged or relayed: the {@code Authorization} header is forwarded unchanged.
 *
 * <p>CORS is handled here, in front of authentication, so that 401 and 429 responses also carry
 * the CORS headers and the browser lets the frontend see them (it refreshes the token on 401).
 *
 * <p>Error responses get a Problem Details body from {@link
 * com.cryptotrading.gateway.problem.ProblemDetailsWebFilter}.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    /**
     * Platform endpoints, the API documentation (Swagger UI and the aggregated documents) and the browser WebSocket of
     * market-data, which is authenticated by its one-time ticket (design.md 7.3), not by a JWT.
     */
    static final String[] ANONYMOUS_PATHS = {
        "/actuator/health/**",
        "/actuator/info",
        "/actuator/prometheus",
        "/swagger-ui.html",
        "/swagger-ui/**",
        "/webjars/**",
        "/v3/api-docs/**",
        "/api-docs/**",
        "/ws"
    };

    static final List<String> ALLOWED_METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    @Bean
    SecurityWebFilterChain gatewaySecurityFilterChain(ServerHttpSecurity http, CorsConfigurationSource cors) {
        return http.cors(c -> c.configurationSource(cors))
                .authorizeExchange(exchange -> exchange.pathMatchers(HttpMethod.OPTIONS, "/**")
                        .permitAll()
                        .pathMatchers(ANONYMOUS_PATHS)
                        .permitAll()
                        .pathMatchers("/api/admin/**")
                        .hasRole("ADMIN")
                        // Everything else, including paths without a route (404 for a valid token).
                        .anyExchange()
                        .authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(
                        new ReactiveJwtAuthenticationConverterAdapter(new KeycloakJwtAuthenticationConverter()))))
                // Bearer tokens only: no session, no saved requests, no CSRF, no login forms.
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .requestCache(cache -> cache.requestCache(NoOpServerRequestCache.getInstance()))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .build();
    }

    /** Reads the allowed origins on every request, so a change in Nacos applies immediately. */
    @Bean
    CorsConfigurationSource corsConfigurationSource(EdgeProperties properties) {
        return exchange -> {
            CorsConfiguration config = new CorsConfiguration();
            config.setAllowedOrigins(List.copyOf(properties.getCors().getAllowedOrigins()));
            config.setAllowedMethods(ALLOWED_METHODS);
            config.setAllowedHeaders(List.of(CorsConfiguration.ALL));
            config.setExposedHeaders(List.of("X-RateLimit-Remaining"));
            // Bearer tokens in a header, never cookies.
            config.setAllowCredentials(false);
            config.setMaxAge(3600L);
            return config;
        };
    }
}
