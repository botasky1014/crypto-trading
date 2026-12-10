package com.cryptotrading.ledger.job;

import com.cryptotrading.common.observability.metrics.LedgerMetrics;
import com.cryptotrading.ledger.model.dto.PlatformOverview;
import com.cryptotrading.ledger.service.PlatformQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Gauges of the platform's funds (design.md 9.3), read from the database every 30 s on every instance (cheap
 * aggregates; scrapes never touch the database): {@code platform_funds_available{asset}},
 * {@code platform_funds_allocated{asset}} (what the users hold), {@code platform_openings_left} and
 * {@code ledger_reconcile_diff_current} (OPEN differences). The "Platform Funds" dashboard (P4-T10) shows them.
 */
@Component
public class PlatformGaugesJob {

    private static final Logger log = LoggerFactory.getLogger(PlatformGaugesJob.class);

    private final PlatformQueryService platform;
    private final LedgerMetrics metrics;

    public PlatformGaugesJob(PlatformQueryService platform, LedgerMetrics metrics) {
        this.platform = platform;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${ledger.gauges.refresh-interval:30s}", initialDelayString = "5s")
    public void refresh() {
        try {
            PlatformOverview overview = platform.overview();
            metrics.openReconcileDiffs(overview.reconcile().openDiffs());
            metrics.openingsLeft(overview.openingsLeft());
            for (PlatformOverview.PlatformAsset asset : overview.assets()) {
                metrics.platformFunds(asset.asset(), asset.platformAvailable(), asset.allocated());
            }
        } catch (RuntimeException e) {
            log.warn("Refreshing the platform gauges failed: {}", e.toString());
        }
    }
}
