package com.cryptotrading.ledger.model.enums;

/** What started a reconciliation run. */
public enum ReconcileTrigger {
    /** The hourly job. */
    SCHEDULED,
    /** An admin ({@code POST /api/admin/reconcile/run}). */
    MANUAL
}
