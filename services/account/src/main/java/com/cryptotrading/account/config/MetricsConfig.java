package com.cryptotrading.account.config;

import com.cryptotrading.common.observability.metrics.AccountMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The account metrics facade (design.md 9.3): one instance, it holds the registered users gauge. */
@Configuration(proxyBeanMethods = false)
class MetricsConfig {

    @Bean
    AccountMetrics accountMetrics(MeterRegistry registry) {
        return new AccountMetrics(registry);
    }
}
