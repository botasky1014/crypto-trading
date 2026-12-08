package com.cryptotrading.audit.service.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * Metrics of design.md 9.3:
 *
 * <ul>
 *   <li>{@code audit_events_total{service, action, result}}: records stored by this instance;
 *   <li>{@code audit_chain_broken{partition}}: 1 when the latest check found the chain broken, else 0. Read from the
 *       database by every instance (use {@code max}).
 * </ul>
 */
@Component
class AuditMetrics {

    /** Partitions of audit.events (design.md 6.2): the gauge exists for each from the start. */
    static final int PARTITIONS = 6;

    private final MeterRegistry registry;
    private final Map<Integer, AtomicInteger> broken = new ConcurrentHashMap<>();

    AuditMetrics(MeterRegistry registry) {
        this.registry = registry;
        for (int partition = 0; partition < PARTITIONS; partition++) {
            gauge(partition);
        }
    }

    void recorded(String service, String action, String result) {
        Counter.builder("audit.events")
                .description("Audit records stored")
                .tag("service", service)
                .tag("action", action)
                .tag("result", result)
                .register(registry)
                .increment();
    }

    /** Sets every known chain to 0 except {@code brokenPartitions}. */
    void chainsBroken(Collection<Integer> brokenPartitions) {
        brokenPartitions.forEach(this::gauge);
        broken.forEach((partition, value) -> value.set(brokenPartitions.contains(partition) ? 1 : 0));
    }

    private AtomicInteger gauge(int partition) {
        return broken.computeIfAbsent(partition, p -> {
            AtomicInteger value = new AtomicInteger();
            Gauge.builder("audit.chain.broken", value, AtomicInteger::get)
                    .description("1 when the latest check found the hash chain of the partition broken")
                    .tag("partition", Integer.toString(p))
                    .register(registry);
            return value;
        });
    }
}
