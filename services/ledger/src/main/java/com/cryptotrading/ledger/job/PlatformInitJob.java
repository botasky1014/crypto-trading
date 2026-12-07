package com.cryptotrading.ledger.job;

import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.cryptotrading.ledger.service.PlatformService;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Initializes PLATFORM from the Alpaca account at startup (design.md 5.4.6, P4-T02), in the background with
 * retries, so a slow Alpaca does not block the start. Each attempt takes the ShedLock lock {@value #LOCK_NAME}:
 * instances starting together initialize once, and the service checks that PLATFORM has no balance yet.
 */
@Component
public class PlatformInitJob {

    private static final Logger log = LoggerFactory.getLogger(PlatformInitJob.class);

    static final String LOCK_NAME = "platform-init";
    /** A run that takes longer has hung; the lock is released so another instance can try. */
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(5);

    private final PlatformService platformService;
    private final LockingTaskExecutor lockingTaskExecutor;
    private final LedgerProperties properties;
    private final Clock clock;

    public PlatformInitJob(
            PlatformService platformService,
            LockingTaskExecutor lockingTaskExecutor,
            LedgerProperties properties,
            ObjectProvider<Clock> clock) {
        this.platformService = platformService;
        this.lockingTaskExecutor = lockingTaskExecutor;
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initializeAtStartup() {
        if (properties.getPlatformInit().isAtStartup()) {
            Thread.ofVirtual().name("platform-init").start(this::initializeWithRetries);
        }
    }

    /**
     * Runs the initialization if this instance gets the lock.
     *
     * @return the result, empty when another instance holds the lock
     */
    public Optional<PlatformInitResult> runOnce() {
        LockConfiguration lock = new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO);
        try {
            LockingTaskExecutor.TaskResult<PlatformInitResult> result =
                    lockingTaskExecutor.executeWithLock(platformService::initializeFromAlpaca, lock);
            if (!result.wasExecuted()) {
                log.info("PLATFORM initialization skipped: another instance holds lock {}", LOCK_NAME);
            }
            return Optional.ofNullable(result.getResult());
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("PLATFORM initialization failed", e);
        }
    }

    private void initializeWithRetries() {
        int attempts = properties.getPlatformInit().getStartupAttempts();
        Duration wait = Duration.ofSeconds(2);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                Optional<PlatformInitResult> result = runOnce();
                if (result.isPresent() && !result.get().initialized()) {
                    log.info("PLATFORM already initialized");
                }
                return;
            } catch (RuntimeException e) {
                log.warn("PLATFORM initialization failed (attempt {}/{}): {}", attempt, attempts, e.toString());
            }
            if (attempt < attempts) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                wait = wait.multipliedBy(2);
            }
        }
        log.error("PLATFORM initialization gave up after {} attempts; restart the service to try again", attempts);
    }
}
