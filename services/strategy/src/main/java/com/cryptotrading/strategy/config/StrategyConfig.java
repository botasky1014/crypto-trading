package com.cryptotrading.strategy.config;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Business settings of strategy, and the clock (replaced in tests). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StrategyProperties.class)
public class StrategyConfig {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }
}
