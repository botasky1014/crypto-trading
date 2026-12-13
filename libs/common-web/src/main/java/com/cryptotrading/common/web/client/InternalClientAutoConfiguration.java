package com.cryptotrading.common.web.client;

import com.cryptotrading.common.web.tls.InternalTls;
import com.cryptotrading.common.web.tls.InternalTlsAutoConfiguration;
import io.micrometer.observation.ObservationRegistry;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.ClientHttpRequestInterceptor;

/**
 * {@link InternalHttpClients} for services that call {@code /internal/**} of others (P4-T04): needs the starters
 * spring-boot-starter-security-oauth2-client (tokens) and, for service discovery, spring-cloud-starter-loadbalancer,
 * and the client secret ({@code crypto-trading.internal-client.client-secret}, from Vault).
 */
@AutoConfiguration(
        afterName = "org.springframework.cloud.client.loadbalancer.LoadBalancerAutoConfiguration",
        after = InternalTlsAutoConfiguration.class)
@ConditionalOnClass(
        name = {
            "org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager",
            "org.springframework.web.client.RestClient"
        })
@ConditionalOnProperty(prefix = InternalClientProperties.PREFIX, name = "client-secret")
@EnableConfigurationProperties(InternalClientProperties.class)
public class InternalClientAutoConfiguration {

    static final String ISSUER_URI = "spring.security.oauth2.resourceserver.jwt.issuer-uri";

    /** The load balancer interceptor, when the service has one. */
    public record LoadBalancing(Supplier<@Nullable ClientHttpRequestInterceptor> interceptor) {}

    @Bean
    @ConditionalOnMissingBean
    InternalHttpClients internalHttpClients(
            InternalClientProperties properties,
            Environment environment,
            ObjectProvider<LoadBalancing> loadBalancing,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<InternalTls> tls) {
        String clientId = properties.clientId() != null
                ? properties.clientId()
                : "svc-" + environment.getRequiredProperty("spring.application.name");
        String tokenUri = properties.tokenUri() != null
                ? properties.tokenUri()
                : environment.getRequiredProperty(ISSUER_URI) + "/protocol/openid-connect/token";
        LoadBalancing lb = loadBalancing.getIfAvailable();
        return new InternalHttpClients(
                clientId,
                Objects.requireNonNull(properties.clientSecret()),
                tokenUri,
                properties.connectTimeout(),
                properties.readTimeout(),
                properties.urls(),
                lb == null ? null : lb.interceptor().get(),
                observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP),
                // mTLS (P9-T11): the certificate of this service when the Helm chart switched it on.
                tls.stream().map(InternalTls::sslContext).findFirst().orElse(null));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor")
    static class LoadBalancerConfiguration {

        @Bean
        @ConditionalOnMissingBean
        LoadBalancing internalClientLoadBalancing(
                ObjectProvider<org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor> lb) {
            return new LoadBalancing(lb::getIfAvailable);
        }
    }
}
