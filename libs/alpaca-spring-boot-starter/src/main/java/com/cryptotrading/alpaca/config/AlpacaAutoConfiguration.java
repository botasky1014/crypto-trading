package com.cryptotrading.alpaca.config;

import com.cryptotrading.alpaca.client.AlpacaClientFactory;
import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Alpaca integration; a service only needs the starter dependency and the Vault import. */
@AutoConfiguration
@EnableConfigurationProperties(AlpacaProperties.class)
public class AlpacaAutoConfiguration {

    /** Fails the startup when an endpoint is not paper trading / market data (design.md 8.3). */
    @Bean
    AlpacaLiveGuard alpacaLiveGuard(AlpacaProperties properties) {
        return AlpacaLiveGuard.verify(properties);
    }

    /** The guard parameter makes the check run before any client exists. */
    @Bean
    @ConditionalOnMissingBean
    AlpacaTradingApi alpacaTradingApi(
            AlpacaLiveGuard guard,
            AlpacaProperties properties,
            ObjectProvider<ObservationRegistry> registry,
            ObjectProvider<AlpacaRateLimiter> rateLimiter,
            ObjectProvider<MeterRegistry> meterRegistry) {
        return AlpacaClientFactory.trading(
                properties,
                registry.getIfAvailable(() -> ObservationRegistry.NOOP),
                rateLimiter.getIfAvailable(),
                meterRegistry.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    AlpacaMarketDataApi alpacaMarketDataApi(
            AlpacaLiveGuard guard,
            AlpacaProperties properties,
            ObjectProvider<ObservationRegistry> registry,
            ObjectProvider<AlpacaRateLimiter> rateLimiter,
            ObjectProvider<MeterRegistry> meterRegistry) {
        return AlpacaClientFactory.marketData(
                properties,
                registry.getIfAvailable(() -> ObservationRegistry.NOOP),
                rateLimiter.getIfAvailable(),
                meterRegistry.getIfAvailable());
    }
}
