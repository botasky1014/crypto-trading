package com.cryptotrading.marketdata.job;

import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.model.dto.AssetSyncResult;
import com.cryptotrading.marketdata.service.AssetService;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Asset sync from Alpaca (P3-T03): once at startup and daily ({@code market-data.assets.sync-cron}, UTC).
 * Every run takes the ShedLock lock {@value #LOCK_NAME}; an instance that finds it taken skips the run, and
 * after a run the others skip for {@code market-data.assets.sync-min-interval} (e.g. several instances
 * starting together sync once).
 */
@Component
public class AssetSyncJob {

    private static final Logger log = LoggerFactory.getLogger(AssetSyncJob.class);

    static final String LOCK_NAME = "asset-sync";
    /** A run that takes longer has hung; the lock is released so another instance can try. */
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(10);

    private final AssetService assetService;
    private final LockingTaskExecutor lockingTaskExecutor;
    private final MarketDataProperties properties;
    private final Clock clock;

    public AssetSyncJob(
            AssetService assetService,
            LockingTaskExecutor lockingTaskExecutor,
            MarketDataProperties properties,
            ObjectProvider<Clock> clock) {
        this.assetService = assetService;
        this.lockingTaskExecutor = lockingTaskExecutor;
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(cron = "${market-data.assets.sync-cron:0 5 0 * * *}", zone = "UTC")
    public void scheduledSync() {
        try {
            syncOnce();
        } catch (RuntimeException e) {
            log.error("Scheduled asset sync failed; the old rules stay in use", e);
        }
    }

    /** Syncs in the background at startup, with retries, so a failing Alpaca does not block the start. */
    @EventListener(ApplicationReadyEvent.class)
    public void syncAtStartup() {
        if (properties.getAssets().isSyncAtStartup()) {
            Thread.ofVirtual().name("asset-sync-startup").start(this::syncWithRetries);
        }
    }

    /**
     * Runs the sync if this instance gets the lock.
     *
     * @return the result, empty when another instance holds the lock or ran it moments ago
     */
    public Optional<AssetSyncResult> syncOnce() {
        LockConfiguration lock = new LockConfiguration(
                clock.instant(),
                LOCK_NAME,
                LOCK_AT_MOST_FOR,
                properties.getAssets().getSyncMinInterval());
        try {
            LockingTaskExecutor.TaskResult<AssetSyncResult> result =
                    lockingTaskExecutor.executeWithLock(assetService::syncFromAlpaca, lock);
            if (!result.wasExecuted()) {
                log.info("Asset sync skipped: another instance holds lock {} or ran it recently", LOCK_NAME);
            }
            return Optional.ofNullable(result.getResult());
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Asset sync failed", e);
        }
    }

    private void syncWithRetries() {
        int attempts = properties.getAssets().getStartupSyncAttempts();
        Duration wait = Duration.ofSeconds(2);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                syncOnce();
                return;
            } catch (RuntimeException e) {
                log.warn("Asset sync at startup failed (attempt {}/{}): {}", attempt, attempts, e.toString());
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
        log.error("Asset sync at startup gave up after {} attempts; next try at the scheduled time", attempts);
    }
}
