package com.cryptotrading.ledger.config;

import com.cryptotrading.common.observability.metrics.LedgerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The metrics facade of design.md 9.3 for ledger (P8-T04): one instance, shared by the jobs and services. */
@Configuration(proxyBeanMethods = false)
class MetricsConfig {

    @Bean
    LedgerMetrics ledgerMetrics(MeterRegistry registry) {
        return new LedgerMetrics(registry);
    }
}
