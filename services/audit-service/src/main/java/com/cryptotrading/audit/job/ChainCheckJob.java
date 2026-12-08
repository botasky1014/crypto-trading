package com.cryptotrading.audit.job;

import com.cryptotrading.audit.service.ChainCheckService;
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
 * Daily check of every hash chain (design.md 5.9.4; {@code audit.chain-check.cron}, UTC) on one instance (ShedLock
 * {@value #LOCK_NAME}), and the refresh of {@code audit_chain_broken} on every instance.
 */
@Component
public class ChainCheckJob {

    private static final Logger log = LoggerFactory.getLogger(ChainCheckJob.class);

    static final String LOCK_NAME = "audit-chain-check";
    static final Duration LOCK_AT_MOST_FOR = Duration.ofHours(1);

    private final ChainCheckService chainCheck;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    public ChainCheckJob(ChainCheckService chainCheck, LockingTaskExecutor locks, ObjectProvider<Clock> clock) {
        this.chainCheck = chainCheck;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(cron = "${audit.chain-check.cron:0 15 2 * * *}", zone = "UTC")
    public void scheduledCheck() {
        try {
            locks.executeWithLock(
                    (Runnable) chainCheck::checkAll,
                    new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.error("Audit chain check failed", e);
        }
    }

    @Scheduled(fixedDelayString = "${audit.chain-check.gauge-refresh:30s}")
    public void refreshGauges() {
        try {
            chainCheck.refreshGauges();
        } catch (RuntimeException e) {
            log.warn("Could not refresh audit_chain_broken: {}", e.toString());
        }
    }
}
