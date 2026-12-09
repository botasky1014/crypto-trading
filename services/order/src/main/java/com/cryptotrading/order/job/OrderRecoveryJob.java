package com.cryptotrading.order.job;

import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.service.RecoveryService;
import java.time.Clock;
import java.time.Duration;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The recovery jobs of design.md 5.3.4 / 5.3.5 (P5-T07), each on one instance at a time (ShedLock): UNKNOWN recovery
 * with the stuck NEW orders every 10 s, the open orders poll every 30 s. The UNKNOWN gauge is read on every instance.
 */
@Component
class OrderRecoveryJob {

    static final String UNKNOWN_LOCK = "order-unknown-recovery";
    static final String POLL_LOCK = "order-open-orders-poll";

    /** Actor of the audit records the recovery writes (ORDER_RECOVER, P6-T04). */
    static final String AUDIT_ACTOR = AuditContext.SYSTEM_PREFIX + "order-recovery";

    /** Longer than a round can take (a batch of Alpaca queries with retries); released when the round ends. */
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(5);

    private static final Logger log = LoggerFactory.getLogger(OrderRecoveryJob.class);

    private final RecoveryService recovery;
    private final LockingTaskExecutor locks;
    private final OrderProperties properties;
    private final Clock clock;

    OrderRecoveryJob(
            RecoveryService recovery,
            LockingTaskExecutor locks,
            OrderProperties properties,
            ObjectProvider<Clock> clock) {
        this.recovery = recovery;
        this.locks = locks;
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(
            fixedDelayString = "${order.recovery.unknown-interval:10s}",
            initialDelayString = "${order.recovery.unknown-interval:10s}")
    void recoverUnknown() {
        locked(
                UNKNOWN_LOCK,
                () -> AuditContext.runAsSystem(AUDIT_ACTOR, () -> {
                    recovery.recoverUnknown();
                    recovery.releaseStuckNew();
                }));
    }

    @Scheduled(
            fixedDelayString = "${order.recovery.poll-interval:30s}",
            initialDelayString = "${order.recovery.poll-interval:30s}")
    void pollOpenOrders() {
        locked(POLL_LOCK, () -> AuditContext.runAsSystem(AUDIT_ACTOR, recovery::pollOpenOrders));
    }

    @Scheduled(fixedDelayString = "${order.recovery.gauge-interval:15s}")
    void refreshGauge() {
        try {
            recovery.refreshGauges();
        } catch (RuntimeException e) {
            log.warn("Refreshing the order status gauges failed: {}", e.toString());
        }
    }

    private void locked(String name, Runnable task) {
        if (!properties.getRecovery().isEnabled()) {
            return;
        }
        try {
            locks.executeWithLock(task, new LockConfiguration(clock.instant(), name, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.error("Recovery job {} failed", name, e);
        }
    }
}
