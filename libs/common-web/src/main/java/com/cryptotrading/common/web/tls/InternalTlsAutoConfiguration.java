package com.cryptotrading.common.web.tls;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.ssl.SslBundleRegistrar;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundleRegistry;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/**
 * Service-to-service mTLS (design.md 8.4, P9-T11) when {@code crypto-trading.tls.bundle} names an SSL bundle: the
 * Helm charts set it together with the bundle ({@code spring.ssl.bundle.pem.internal}), {@code server.ssl.*}, the
 * gRPC SSL properties and Nacos' {@code secure} flag. Without the property nothing changes (Compose, bootRun, tests).
 *
 * <p>The dynamic bundle is registered while Spring Boot builds its bundle registry (an {@link SslBundleRegistrar}
 * after the one of {@code spring.ssl.bundle.*}), so beans that look it up early (the gateway's HTTP client, gRPC
 * channels) find it.
 */
@AutoConfiguration(afterName = "org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration")
@ConditionalOnProperty(prefix = InternalTlsProperties.PREFIX, name = "bundle")
@EnableConfigurationProperties(InternalTlsProperties.class)
public class InternalTlsAutoConfiguration {

    @Bean
    InternalTlsRegistrar internalTlsRegistrar(InternalTlsProperties properties) {
        return new InternalTlsRegistrar(properties);
    }

    @Bean
    InternalTls internalTls(InternalTlsRegistrar registrar, SslBundles sslBundles) {
        // Asking for the registry makes sure it, and so the registrar, has run.
        sslBundles.getBundleNames();
        return registrar.tls();
    }

    static final class InternalTlsRegistrar implements SslBundleRegistrar, Ordered {

        private final InternalTlsProperties properties;
        private @Nullable InternalTls tls;

        InternalTlsRegistrar(InternalTlsProperties properties) {
            this.properties = properties;
        }

        @Override
        public void registerBundles(SslBundleRegistry registry) {
            if (!(registry instanceof SslBundles bundles)) {
                throw new IllegalStateException("The SSL bundle registry is not readable: " + registry.getClass());
            }
            String base = Objects.requireNonNull(properties.bundle());
            if (bundles.getBundleNames().contains(base)) {
                tls = new InternalTls(bundles, registry, base, properties.dynamicBundle());
            } else {
                bundles.addBundleRegisterHandler((name, bundle) -> {
                    if (name.equals(base) && tls == null) {
                        tls = new InternalTls(bundles, registry, base, properties.dynamicBundle());
                    }
                });
            }
        }

        InternalTls tls() {
            if (tls == null) {
                throw new IllegalStateException("No SSL bundle named " + properties.bundle()
                        + " (spring.ssl.bundle.pem." + properties.bundle() + ")");
            }
            return tls;
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }
}
