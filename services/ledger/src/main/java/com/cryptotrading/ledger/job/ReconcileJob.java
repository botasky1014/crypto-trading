package com.cryptotrading.ledger.job;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import com.cryptotrading.ledger.service.ReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hourly platform reconciliation (design.md 5.4.6, P4-T08; {@code ledger.reconcile.cron}, UTC). One instance runs
 * it: the service takes the ShedLock lock; an instance that finds it taken skips.
 */
@Component
public class ReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);

    static final String ACTOR = "system:ledger-reconcile";

    private final ReconcileService reconcileService;

    public ReconcileJob(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(cron = "${ledger.reconcile.cron:0 0 * * * *}", zone = "UTC")
    public void scheduledRun() {
        try {
            reconcileService.run(ReconcileTrigger.SCHEDULED, ACTOR);
        } catch (BusinessException e) {
            log.info("Scheduled reconciliation skipped: {}", e.getMessage());
        } catch (RuntimeException e) {
            log.error("Scheduled reconciliation failed", e);
        }
    }
}
