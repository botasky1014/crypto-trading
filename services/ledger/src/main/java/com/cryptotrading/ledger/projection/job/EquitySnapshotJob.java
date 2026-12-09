package com.cryptotrading.ledger.projection.job;

import com.cryptotrading.ledger.projection.service.PortfolioProjectionService;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hourly equity snapshot of every user with a holding (design.md 5.4.7; {@code ledger.portfolio.snapshot-cron}, UTC),
 * stamped with the full hour, on one instance (ShedLock). A second run of the same hour writes nothing. Also drops TRADE
 * legs that waited for their other leg more than an hour.
 */
@Component
public class EquitySnapshotJob {

    private static final Logger log = LoggerFactory.getLogger(EquitySnapshotJob.class);

    static final String LOCK_NAME = "portfolio-equity-snapshot";
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(10);
    private static final Duration LOCK_AT_LEAST_FOR = Duration.ofMinutes(1);
    private static final Duration PENDING_LEG_MAX_AGE = Duration.ofHours(1);

    private final PortfolioQueryService queries;
    private final PortfolioProjectionService projection;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    public EquitySnapshotJob(
            PortfolioQueryService queries,
            PortfolioProjectionService projection,
            LockingTaskExecutor locks,
            ObjectProvider<Clock> clock) {
        this.queries = queries;
        this.projection = projection;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(cron = "${ledger.portfolio.snapshot-cron:0 0 * * * *}", zone = "UTC")
    public void scheduledRun() {
        try {
            run();
        } catch (RuntimeException e) {
            log.error("Equity snapshot failed", e);
        }
    }

    /** Takes the snapshot of the current hour if this instance gets the lock; returns how many were written. */
    public int run() {
        Instant now = clock.instant();
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        LockConfiguration lock = new LockConfiguration(now, LOCK_NAME, LOCK_AT_MOST_FOR, LOCK_AT_LEAST_FOR);
        try {
            LockingTaskExecutor.TaskResult<Integer> result = locks.executeWithLock(
                    () -> {
                        projection.dropPendingLegs(now.minus(PENDING_LEG_MAX_AGE));
                        return queries.snapshotAll(hour);
                    },
                    lock);
            Integer written = result.getResult();
            if (!result.wasExecuted() || written == null) {
                log.info("Equity snapshot skipped: another instance holds lock {}", LOCK_NAME);
                return 0;
            }
            log.info("Equity snapshot of {}: {} users", hour, written);
            return written;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Equity snapshot failed", e);
        }
    }
}
