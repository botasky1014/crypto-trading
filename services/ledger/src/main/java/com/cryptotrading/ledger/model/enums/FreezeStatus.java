package com.cryptotrading.ledger.model.enums;

/** State of a freeze (table balance_freeze). */
public enum FreezeStatus {
    /** Something is still frozen. */
    ACTIVE,
    /** consumed + released = amount: nothing is frozen any more. */
    CLOSED
}
