package com.cryptotrading.common.web.tls;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Service-to-service mTLS (design.md 8.4, P9-T11), switched on only by the Helm charts (Compose and bootRun stay
 * plain HTTP).
 *
 * @param bundle the SSL bundle with this service's certificate and the internal CA ({@code spring.ssl.bundle.pem.
 *     <bundle>}, reloaded on update); {@code null}: no mTLS
 * @param dynamicBundle name under which {@link InternalTlsAutoConfiguration} registers the same certificate with
 *     reloading managers and without host name checks, for clients and the gRPC server
 * @param requireClientCertificate {@code /internal/**} also needs a client certificate of the internal CA (on top
 *     of the token scope)
 */
@ConfigurationProperties(InternalTlsProperties.PREFIX)
public record InternalTlsProperties(
        @Nullable String bundle,

        @DefaultValue(InternalTlsProperties.DEFAULT_DYNAMIC_BUNDLE)
        String dynamicBundle,

        @DefaultValue("true") boolean requireClientCertificate) {

    public static final String PREFIX = "crypto-trading.tls";

    public static final String DEFAULT_DYNAMIC_BUNDLE = "internal-dynamic";
}
