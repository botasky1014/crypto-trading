package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Audit metrics of design.md 9.3, reported by audit-service: {@code audit_events_total{service,action,result}}
 * (records stored by this instance) and {@code audit_chain_broken{partition}} (1 when the latest check found the
 * chain broken; read from the database by every instance, use {@code max}).
 */
public final class AuditMetrics {

    public static final String EVENTS = "audit.events";
    public static final String CHAIN_BROKEN = "audit.chain.broken";

    private final MeterRegistry registry;
    private final Map<Integer, AtomicInteger> broken = new ConcurrentHashMap<>();

    /** @param partitions partitions of audit.events: the chain gauge exists for each from the start. */
    public AuditMetrics(MeterRegistry registry, int partitions) {
        this.registry = registry;
        for (int partition = 0; partition < partitions; partition++) {
            gauge(partition);
        }
    }

    public void recorded(String service, String action, String result) {
        Counter.builder(EVENTS)
                .description("Audit records stored")
                .tag("service", service)
                .tag("action", action)
                .tag("result", result)
                .register(registry)
                .increment();
    }

    /** Sets every known chain to 0 except {@code brokenPartitions}. */
    public void chainsBroken(Collection<Integer> brokenPartitions) {
        brokenPartitions.forEach(this::gauge);
        broken.forEach((partition, value) -> value.set(brokenPartitions.contains(partition) ? 1 : 0));
    }

    private AtomicInteger gauge(int partition) {
        return broken.computeIfAbsent(partition, p -> {
            AtomicInteger value = new AtomicInteger();
            Gauge.builder(CHAIN_BROKEN, value, AtomicInteger::get)
                    .description("1 when the latest check found the hash chain of the partition broken")
                    .tag("partition", Integer.toString(p))
                    .register(registry);
            return value;
        });
    }
}
