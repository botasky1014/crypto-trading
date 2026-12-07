package com.cryptotrading.ledger.model.enums;

/** Outcome of a reconciliation run (table reconcile_run). */
public enum ReconcileResult {
    /** Every asset within tolerance. */
    OK,
    /** At least one asset out of tolerance (an OPEN difference). */
    DIFF,
    /** Alpaca or the database failed; nothing was compared. */
    FAILED
}
