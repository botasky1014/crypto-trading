package com.cryptotrading.account.job;

import com.cryptotrading.account.service.ResetService;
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
 * Continues resets that have been quiet for {@code account.reset.stuck-after} (5 minutes): their instance died or
 * stopped waiting (design.md 5.1.2, P6-T07). One instance at a time (ShedLock); taking a reset over is guarded by
 * its heartbeat, so a reset runs on one instance.
 */
@Component
class ResetRecoveryJob {

    private static final String LOCK = "account-reset-recovery";
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(ResetRecoveryJob.class);

    private final ResetService resets;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    ResetRecoveryJob(ResetService resets, LockingTaskExecutor locks, ObjectProvider<Clock> clock) {
        this.resets = resets;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(
            fixedDelayString = "${account.reset.recovery-interval:1m}",
            initialDelayString = "${account.reset.recovery-interval:1m}")
    void resume() {
        try {
            Runnable task = resets::resumeStuck;
            locks.executeWithLock(task, new LockConfiguration(clock.instant(), LOCK, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.error("Reset recovery failed", e);
        }
    }
}
