package com.cryptotrading.ledger.model.enums;

/** State of a reconciliation difference (table reconcile_diff). */
public enum ReconcileDiffStatus {
    /** Waiting for an admin; at most one per asset. */
    OPEN,
    /** An admin booked the difference to PLATFORM (RECONCILE posting). */
    CONFIRMED,
    /** A later run found the asset within tolerance again; nothing was booked. */
    RESOLVED
}
