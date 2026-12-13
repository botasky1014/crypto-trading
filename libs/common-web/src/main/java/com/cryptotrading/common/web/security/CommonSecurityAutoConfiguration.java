package com.cryptotrading.common.web.security;

import com.cryptotrading.common.web.problem.ProblemDetailsSecurityHandler;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.servlet.DispatcherServlet;
import tools.jackson.databind.json.JsonMapper;

/**
 * Default security of every servlet service: a stateless OAuth2 Resource Server that checks the
 * Keycloak JWT again behind the gateway (design.md 8.2). The issuer comes from {@code
 * spring.security.oauth2.resourceserver.jwt.issuer-uri} (default in {@link SecurityDefaults}).
 *
 * <table>
 *   <caption>Rules, first match wins</caption>
 *   <tr><td>{@code /actuator/health/**}, {@code /actuator/info}, {@code /actuator/prometheus},
 *       {@code /v3/api-docs/**}, {@code /error}</td><td>anonymous</td></tr>
 *   <tr><td>{@code /internal/**}</td><td>scope {@code internal.<spring.application.name>} (service clients,
 *       P4-T04), overridable with {@value #INTERNAL_SCOPE}; user tokens never carry it. With mTLS (P9-T11,
 *       {@code crypto-trading.tls.bundle}) also a client certificate, which Tomcat has already checked against the
 *       internal CA ({@code server.ssl.client-auth=want})</td></tr>
 *   <tr><td>{@code /api/admin/**}</td><td>role {@code admin}</td></tr>
 *   <tr><td>everything else</td><td>any authenticated user</td></tr>
 * </table>
 *
 * <p>{@code /actuator/prometheus} is anonymous so Prometheus can scrape it without a token; only
 * Prometheus reaches it locally, and NetworkPolicy restricts it in Kubernetes (P9).
 *
 * <p>A service adds anonymous paths of its own with {@value #EXTRA_ANONYMOUS_PATHS} (a list of
 * path patterns, read at startup), e.g. an endpoint that authenticates in another way such as the
 * one-time ticket of market-data's WebSocket. A service that needs different rules defines its own
 * {@link SecurityFilterChain} bean, and this one backs off.
 */
@AutoConfiguration(
        beforeName = {
            "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
            "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web."
                    + "OAuth2ResourceServerWebSecurityAutoConfiguration"
        })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({DispatcherServlet.class, SecurityFilterChain.class})
public class CommonSecurityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CommonSecurityAutoConfiguration.class);

    static final String EXTRA_ANONYMOUS_PATHS = "crypto-trading.security.anonymous-paths";

    /** Scope a token needs for this service's {@code /internal/**} (design.md 8.1, 7.2). */
    static final String INTERNAL_SCOPE = "crypto-trading.security.internal-scope";

    /** Set by mTLS (P9-T11): {@code /internal/**} needs a client certificate as well. */
    static final String TLS_BUNDLE = "crypto-trading.tls.bundle";

    static final String TLS_REQUIRE_CLIENT_CERTIFICATE = "crypto-trading.tls.require-client-certificate";

    /** Where the servlet container puts the client's verified certificate chain. */
    static final String CLIENT_CERTIFICATE_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";

    static final String[] ANONYMOUS_PATHS = {
        "/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/v3/api-docs/**", "/error"
    };

    /**
     * {@code internal.<application name>} unless {@value #INTERNAL_SCOPE} says otherwise; {@code null} (everything
     * under {@code /internal} denied) when neither is set.
     */
    static @Nullable String internalScope(Environment environment) {
        String configured = environment.getProperty(INTERNAL_SCOPE);
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        String application = environment.getProperty("spring.application.name");
        if (application == null || application.isBlank()) {
            log.warn("No spring.application.name and no {}: /internal/** is denied to everyone", INTERNAL_SCOPE);
            return null;
        }
        return "internal." + application;
    }

    static boolean requiresClientCertificate(Environment environment) {
        String bundle = environment.getProperty(TLS_BUNDLE);
        return bundle != null
                && !bundle.isBlank()
                && environment.getProperty(TLS_REQUIRE_CLIENT_CERTIFICATE, Boolean.class, true);
    }

    @Bean
    @ConditionalOnMissingBean
    KeycloakJwtAuthenticationConverter keycloakJwtAuthenticationConverter() {
        return new KeycloakJwtAuthenticationConverter();
    }

    @Bean
    @ConditionalOnMissingBean
    ProblemDetailsSecurityHandler problemDetailsSecurityHandler(
            JsonMapper jsonMapper, ObjectProvider<AccessDeniedListener> deniedListeners) {
        return new ProblemDetailsSecurityHandler(
                jsonMapper, deniedListeners.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    SecurityFilterChain cryptoTradingSecurityFilterChain(
            HttpSecurity http,
            KeycloakJwtAuthenticationConverter jwtAuthenticationConverter,
            ProblemDetailsSecurityHandler problemHandler,
            Environment environment) {
        List<String> extra = Binder.get(environment)
                .bind(EXTRA_ANONYMOUS_PATHS, Bindable.listOf(String.class))
                .orElse(List.of());
        String[] anonymousPaths =
                Stream.concat(Arrays.stream(ANONYMOUS_PATHS), extra.stream()).toArray(String[]::new);
        String internalScope = internalScope(environment);
        AuthorizationManager<RequestAuthorizationContext> internal = internalScope == null
                ? AuthorizationManagers.anyOf()
                : AuthorityAuthorizationManager.hasAuthority("SCOPE_" + internalScope);
        if (requiresClientCertificate(environment)) {
            internal = AuthorizationManagers.allOf(
                    internal,
                    (authentication, context) -> new AuthorizationDecision(
                            context.getRequest().getAttribute(CLIENT_CERTIFICATE_ATTRIBUTE) != null));
        }
        AuthorizationManager<RequestAuthorizationContext> internalAccess = internal;
        return http.authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.OPTIONS, "/**")
                        .permitAll()
                        .requestMatchers(anonymousPaths)
                        .permitAll()
                        .requestMatchers("/internal/**")
                        .access(internalAccess)
                        .requestMatchers("/api/admin/**")
                        .hasRole("ADMIN")
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(
                        oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                                .authenticationEntryPoint(problemHandler)
                                .accessDeniedHandler(problemHandler))
                .exceptionHandling(
                        ex -> ex.authenticationEntryPoint(problemHandler).accessDeniedHandler(problemHandler))
                // Bearer tokens only: no session, no cookies, so CSRF protection does not apply.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                // user.id in the log lines of the request (P8-T03).
                .addFilterAfter(new UserLogFieldFilter(), BearerTokenAuthenticationFilter.class)
                .build();
    }
}
