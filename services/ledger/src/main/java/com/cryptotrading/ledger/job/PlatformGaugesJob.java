package com.cryptotrading.ledger.job;

import com.cryptotrading.ledger.model.dto.PlatformOverview;
import com.cryptotrading.ledger.service.PlatformQueryService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gauges of the platform's funds (design.md 9.3), read from the database every 30 s on every instance (cheap
 * aggregates; scrapes never touch the database): {@code platform_funds_available{asset}} and
 * {@code ledger_reconcile_diff_current} (OPEN differences).
 */
@Component
public class PlatformGaugesJob {

    private static final Logger log = LoggerFactory.getLogger(PlatformGaugesJob.class);

    private final PlatformQueryService platform;
    private final MeterRegistry meters;
    private final Map<String, AtomicReference<BigDecimal>> available = new ConcurrentHashMap<>();
    private final AtomicLong openDiffs = new AtomicLong();

    public PlatformGaugesJob(PlatformQueryService platform, MeterRegistry meters) {
        this.platform = platform;
        this.meters = meters;
        Gauge.builder("ledger.reconcile.diff.current", openDiffs, AtomicLong::get)
                .description("Reconciliation differences waiting for an admin")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ledger.gauges.refresh-interval:30s}", initialDelayString = "5s")
    public void refresh() {
        try {
            PlatformOverview overview = platform.overview();
            openDiffs.set(overview.reconcile().openDiffs());
            for (PlatformOverview.PlatformAsset asset : overview.assets()) {
                available.computeIfAbsent(asset.asset(), this::register).set(asset.platformAvailable());
            }
        } catch (RuntimeException e) {
            log.warn("Refreshing the platform gauges failed: {}", e.toString());
        }
    }

    private AtomicReference<BigDecimal> register(String asset) {
        AtomicReference<BigDecimal> value = new AtomicReference<>(BigDecimal.ZERO);
        Gauge.builder("platform.funds.available", value, v -> v.get().doubleValue())
                .description("PLATFORM's available balance (funds not allocated to users)")
                .tag("asset", asset)
                .register(meters);
        return value;
    }
}
