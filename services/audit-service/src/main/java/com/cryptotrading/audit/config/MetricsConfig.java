package com.cryptotrading.audit.config;

import com.cryptotrading.common.observability.metrics.AuditMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The metrics facade of design.md 9.3 for audit-service (P8-T04). */
@Configuration(proxyBeanMethods = false)
class MetricsConfig {

    /** Partitions of audit.events (design.md 6.2): the chain gauge exists for each from the start. */
    static final int PARTITIONS = 6;

    @Bean
    AuditMetrics auditMetrics(MeterRegistry registry) {
        return new AuditMetrics(registry, PARTITIONS);
    }
}
