package com.cryptotrading.ledger.job;

import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.ledger.service.FeeAdjustService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily fee adjustment (design.md 5.4.5 step 2, P8-T09; {@code ledger.fee-adjust.cron}, UTC). One instance runs it:
 * the service takes the ShedLock lock. A failed run only logs; the next run adjusts the same days again.
 */
@Component
public class FeeAdjustJob {

    private static final Logger log = LoggerFactory.getLogger(FeeAdjustJob.class);

    static final String ACTOR = "system:ledger-fee-adjust";

    private final FeeAdjustService feeAdjust;

    public FeeAdjustJob(FeeAdjustService feeAdjust) {
        this.feeAdjust = feeAdjust;
    }

    @Scheduled(cron = "${ledger.fee-adjust.cron:0 30 0 * * *}", zone = "UTC")
    public void scheduledRun() {
        try {
            AuditContext.runAsSystem(ACTOR, feeAdjust::run);
        } catch (RuntimeException e) {
            log.error("Fee adjustment failed", e);
        }
    }
}
