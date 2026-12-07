package com.cryptotrading.ledger.service;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.ledger.model.dto.ReconcileDiffView;
import com.cryptotrading.ledger.model.dto.ReconcileRunView;
import com.cryptotrading.ledger.model.enums.ReconcileDiffStatus;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import org.jspecify.annotations.Nullable;

/**
 * Platform reconciliation (design.md 5.4.6, P4-T08): invariant 4, Σ(available + frozen) of all accounts = the
 * Alpaca account's balance, per asset within tolerance. Differences are recorded, never corrected automatically.
 */
public interface ReconcileService {

    /**
     * Compares every asset of the ledger and of the Alpaca account (one run at a time across instances, ShedLock
     * {@code platform-reconcile}). An asset out of tolerance gets or updates its OPEN difference; an OPEN
     * difference back within tolerance becomes RESOLVED. Every run is recorded, a failing one as FAILED.
     *
     * @param actor the admin's sub, or {@code system:ledger-reconcile}
     * @throws com.cryptotrading.common.core.error.BusinessException RECONCILE_RUNNING when another run holds the
     *     lock
     */
    ReconcileRunView run(ReconcileTrigger trigger, String actor);

    /** Differences, newest first; all statuses when {@code status} is {@code null}. */
    PageResponse<ReconcileDiffView> diffs(@Nullable ReconcileDiffStatus status, int page, int size);

    /**
     * Books an OPEN difference to PLATFORM's available balance (RECONCILE posting) and marks it CONFIRMED.
     *
     * @throws com.cryptotrading.common.core.error.BusinessException RECONCILE_DIFF_NOT_FOUND, RECONCILE_DIFF_NOT_OPEN,
     *     or INSUFFICIENT_PLATFORM_FUNDS when a negative difference is larger than PLATFORM's available balance
     */
    ReconcileDiffView confirm(long diffId, String reason, String adminId);
}
