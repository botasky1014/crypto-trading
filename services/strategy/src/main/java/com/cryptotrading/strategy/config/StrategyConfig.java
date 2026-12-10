package com.cryptotrading.strategy.config;

import com.cryptotrading.common.observability.metrics.StrategyMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Business settings of strategy, and the clock (replaced in tests). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StrategyProperties.class)
public class StrategyConfig {

    /** The strategy metrics facade (design.md 9.3, P8-T04): signals and the instance runners. */
    @Bean
    StrategyMetrics strategyMetrics(MeterRegistry registry) {
        return new StrategyMetrics(registry);
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }
}
