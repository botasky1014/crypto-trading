package com.cryptotrading.common.web.client;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The service's Keycloak client for calling other services' {@code /internal/**} ({@code crypto-trading.internal-client.*},
 * P4-T04). Read at startup.
 *
 * @param clientId Keycloak client; default {@code svc-<spring.application.name>}
 * @param clientSecret its secret, from Vault {@code secret/crypto-trading/keycloak/<client>}; the clients are only set
 *     up when it is present
 * @param tokenUri token endpoint; default the realm's, derived from the resource server issuer
 * @param connectTimeout connect timeout of every internal call
 * @param readTimeout response timeout of every internal call
 * @param urls fixed base URLs by service id (tests, or running without discovery); other services are reached
 *     through service discovery and the load balancer ({@code http://<service id>})
 */
@ConfigurationProperties(InternalClientProperties.PREFIX)
public record InternalClientProperties(
        @Nullable String clientId,
        @Nullable String clientSecret,
        @Nullable String tokenUri,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        @Nullable Map<String, URI> urls) {

    public static final String PREFIX = "crypto-trading.internal-client";

    public InternalClientProperties {
        urls = urls == null ? Map.of() : Map.copyOf(urls);
    }

    /** Never null after construction. */
    @Override
    public Map<String, URI> urls() {
        return urls == null ? Map.of() : urls;
    }
}
