package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.ReconcileResult;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Result of a reconciliation run.
 *
 * @param diffs the assets out of tolerance in this run (their OPEN differences)
 * @param error why the run failed, for FAILED
 */
public record ReconcileRunView(
        long id,
        Instant startedAt,
        Instant finishedAt,
        ReconcileTrigger trigger,
        ReconcileResult result,
        List<ReconcileDiffView> diffs,
        @Nullable String error) {

    public ReconcileRunView {
        diffs = List.copyOf(diffs);
    }
}
