package com.cryptotrading.audit.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI document ({@code /v3/api-docs}) with the Keycloak login as an OAuth2 authorization code
 * security scheme. OpenAPI 3 has no field for PKCE: Swagger UI enables it on its side (gateway,
 * P1-T04, public client {@code web}).
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    static final String SECURITY_SCHEME = "keycloak";

    @Bean
    OpenAPI auditOpenApi(@Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuerUri) {
        String endpoints = issuerUri + "/protocol/openid-connect";
        SecurityScheme keycloak = new SecurityScheme()
                .type(SecurityScheme.Type.OAUTH2)
                .description("Keycloak login (authorization code + PKCE, client `web`)")
                .flows(new OAuthFlows()
                        .authorizationCode(new OAuthFlow()
                                .authorizationUrl(endpoints + "/auth")
                                .tokenUrl(endpoints + "/token")
                                .refreshUrl(endpoints + "/token")
                                .scopes(new Scopes()
                                        .addString("openid", "OpenID Connect")
                                        .addString("profile", "Username")
                                        .addString("email", "Email address"))));
        return new OpenAPI()
                .info(new Info()
                        .title("audit-service API")
                        .version("1")
                        .description("Audit log search and the user's own activity"))
                .components(new Components().addSecuritySchemes(SECURITY_SCHEME, keycloak))
                .addSecurityItem(new SecurityRequirement().addList(SECURITY_SCHEME));
    }
}
