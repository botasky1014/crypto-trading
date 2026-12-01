package com.cryptotrading.alpaca.config;

import com.cryptotrading.alpaca.client.AlpacaClientFactory;
import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.stream.AlpacaStream;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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

    /**
     * Created but not started: only the Leader starts it (design.md 5.2.2), with {@code start()} /
     * {@code stop()}. Stopped when the context closes.
     */
    @Bean(destroyMethod = "stop")
    @ConditionalOnMissingBean
    MarketDataStream alpacaMarketDataStream(
            AlpacaLiveGuard guard, AlpacaProperties properties, ObjectProvider<MeterRegistry> meterRegistry) {
        return new MarketDataStream(properties, meterRegistry.getIfAvailable());
    }

    /** Created but not started: only the order Leader starts it (design.md 5.3.5). */
    @Bean(destroyMethod = "stop")
    @ConditionalOnMissingBean
    TradeUpdatesStream alpacaTradeUpdatesStream(
            AlpacaLiveGuard guard, AlpacaProperties properties, ObjectProvider<MeterRegistry> meterRegistry) {
        return new TradeUpdatesStream(properties, meterRegistry.getIfAvailable());
    }

    /**
     * Health of the streams ({@code alpacaMarketDataStream}, {@code alpacaTradeUpdatesStream}) when the
     * service has Actuator: UP when not started (not the Leader) or connected; DOWN while a started stream
     * is not connected. Details: running, state, connectedSince, consecutiveFailures, lastError.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class StreamHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "alpacaMarketDataStreamHealthIndicator")
        HealthIndicator alpacaMarketDataStreamHealthIndicator(MarketDataStream stream) {
            return () -> health(stream);
        }

        @Bean
        @ConditionalOnMissingBean(name = "alpacaTradeUpdatesStreamHealthIndicator")
        HealthIndicator alpacaTradeUpdatesStreamHealthIndicator(TradeUpdatesStream stream) {
            return () -> health(stream);
        }

        static Health health(AlpacaStream stream) {
            boolean running = stream.isRunning();
            StreamState state = stream.state();
            Health.Builder health = !running || state == StreamState.CONNECTED ? Health.up() : Health.down();
            health.withDetail("running", running)
                    .withDetail("state", state)
                    .withDetail("consecutiveFailures", stream.consecutiveFailures());
            Instant since = stream.connectedSince();
            if (since != null) {
                health.withDetail("connectedSince", since.toString());
            }
            String lastError = stream.lastError();
            if (lastError != null) {
                health.withDetail("lastError", lastError);
            }
            return health.build();
        }
    }
}
