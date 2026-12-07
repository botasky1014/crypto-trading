package com.cryptotrading.ledger.job;

import com.cryptotrading.ledger.model.dto.InvariantCheckResult;
import com.cryptotrading.ledger.service.InvariantCheckService;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily check of the ledger invariants 1–3 (design.md 5.4.1, P4-T08; {@code ledger.invariant-check.cron}, UTC),
 * on one instance at a time (ShedLock {@value #LOCK_NAME}).
 */
@Component
public class InvariantCheckJob {

    private static final Logger log = LoggerFactory.getLogger(InvariantCheckJob.class);

    static final String LOCK_NAME = "ledger-invariant-check";
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(30);

    private final InvariantCheckService invariantCheckService;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    public InvariantCheckJob(
            InvariantCheckService invariantCheckService, LockingTaskExecutor locks, ObjectProvider<Clock> clock) {
        this.invariantCheckService = invariantCheckService;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(cron = "${ledger.invariant-check.cron:0 30 3 * * *}", zone = "UTC")
    public void scheduledCheck() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            log.error("Ledger invariant check failed", e);
        }
    }

    /**
     * Runs the check if this instance gets the lock.
     *
     * @return the result, empty when another instance holds the lock
     */
    public Optional<InvariantCheckResult> runOnce() {
        LockConfiguration lock = new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO);
        try {
            LockingTaskExecutor.TaskResult<InvariantCheckResult> result =
                    locks.executeWithLock(invariantCheckService::check, lock);
            return Optional.ofNullable(result.getResult());
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Ledger invariant check failed", e);
        }
    }
}
