package com.cryptotrading.common.kafka.outbox;

import com.cryptotrading.common.mybatis.outbox.OutboxStats;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox metrics (P4-T01). Counters per instance; the gauges are read from the shared table, so every instance
 * reports the same value (use {@code max} across instances). Every meter has the tag {@code table} ({@code outbox},
 * or {@code audit_outbox} for common-audit's dispatcher, P6-T02).
 *
 * <ul>
 *   <li>{@code outbox_sent_total{topic, table}}: messages delivered
 *   <li>{@code outbox_send_failed_total{topic, table}}: failed delivery attempts
 *   <li>{@code outbox_pending_current}: messages not delivered yet
 *   <li>{@code outbox_stuck_current}: pending messages that failed at least {@code alert-attempts} times (alert
 *       when &gt; 0)
 *   <li>{@code outbox_oldest_pending_seconds}: age of the oldest pending message
 * </ul>
 */
class OutboxMetrics {

    private final MeterRegistry registry;
    private final String table;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong stuck = new AtomicLong();
    private final AtomicLong oldestPendingMillis = new AtomicLong();

    OutboxMetrics(MeterRegistry registry, String table) {
        this.registry = registry;
        this.table = table;
        Gauge.builder("outbox.pending.current", pending, AtomicLong::get)
                .description("Outbox messages not delivered yet")
                .tag("table", table)
                .register(registry);
        Gauge.builder("outbox.stuck.current", stuck, AtomicLong::get)
                .description("Pending outbox messages that failed at least alert-attempts times")
                .tag("table", table)
                .register(registry);
        TimeGauge.builder("outbox.oldest.pending", oldestPendingMillis, TimeUnit.MILLISECONDS, AtomicLong::get)
                .description("Age of the oldest pending outbox message")
                .tag("table", table)
                .register(registry);
    }

    void sent(String topic) {
        Counter.builder("outbox.sent")
                .description("Outbox messages delivered")
                .tag("topic", topic)
                .tag("table", table)
                .register(registry)
                .increment();
    }

    void failed(String topic) {
        Counter.builder("outbox.send.failed")
                .description("Failed outbox delivery attempts")
                .tag("topic", topic)
                .tag("table", table)
                .register(registry)
                .increment();
    }

    void update(OutboxStats stats) {
        pending.set(stats.pending());
        stuck.set(stats.stuck());
        oldestPendingMillis.set(stats.oldestPendingAge().map(Duration::toMillis).orElse(0L));
    }
}
