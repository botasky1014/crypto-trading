package com.cryptotrading.strategy.job;

import com.cryptotrading.strategy.service.SignalExecutionService;
import java.time.Clock;
import java.time.Duration;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Cancels the orders of paused and deleted instances (a grid's resting limit orders, design.md 5.7.2, P7-T08) until
 * they are final: orders Alpaca has not accepted yet are canceled in a later round. On one service instance at a time
 * (ShedLock). Off with the executor ({@code strategy.executor.enabled=false}).
 */
@Component
@ConditionalOnProperty(name = "strategy.executor.enabled", havingValue = "true", matchIfMissing = true)
class InactiveOrdersCancelJob {

    private static final String LOCK = "strategy-inactive-orders-cancel";
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(2);
    private static final int BATCH = 100;

    private static final Logger log = LoggerFactory.getLogger(InactiveOrdersCancelJob.class);

    private final SignalExecutionService executor;
    private final LockingTaskExecutor locks;
    private final Clock clock;

    InactiveOrdersCancelJob(SignalExecutionService executor, LockingTaskExecutor locks, ObjectProvider<Clock> clock) {
        this.executor = executor;
        this.locks = locks;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(
            fixedDelayString = "${strategy.grid.cancel-interval:15s}",
            initialDelayString = "${strategy.grid.cancel-interval:15s}")
    void cancel() {
        try {
            Runnable task = () -> executor.cancelOrdersOfInactiveInstances(BATCH);
            locks.executeWithLock(task, new LockConfiguration(clock.instant(), LOCK, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.error("Canceling the orders of paused strategy instances failed", e);
        }
    }
}
