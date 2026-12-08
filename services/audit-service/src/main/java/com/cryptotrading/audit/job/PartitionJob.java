package com.cryptotrading.audit.job;

import com.cryptotrading.audit.service.AuditPartitionService;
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
 * Creates next month's partition of {@code audit_log} ahead of time ({@code audit.partitions.cron}, UTC; daily, so
 * a missed run is caught up the next day), on one instance (ShedLock {@value #LOCK_NAME}).
 */
@Component
public class PartitionJob {

    private static final Logger log = LoggerFactory.getLogger(PartitionJob.class);

    static final String LOCK_NAME = "audit-partitions";
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(10);

    private final AuditPartitionService partitions;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    public PartitionJob(AuditPartitionService partitions, LockingTaskExecutor locks, ObjectProvider<Clock> clock) {
        this.partitions = partitions;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(cron = "${audit.partitions.cron:0 5 0 * * *}", zone = "UTC")
    public void scheduledRun() {
        try {
            locks.executeWithLock(
                    (Runnable) () -> partitions.ensureCurrentAndNext(clock.instant()),
                    new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.error("Creating the audit_log partitions failed", e);
        }
    }
}
