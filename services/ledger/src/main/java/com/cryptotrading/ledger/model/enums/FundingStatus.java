package com.cryptotrading.ledger.model.enums;

/** Whether a user got the opening allocation (design.md 5.1.1). Part of the internal API, never rename. */
public enum FundingStatus {
    /** The opening USD was allocated (now or earlier). */
    FUNDED,
    /** PLATFORM had too little USD; the user has balance rows at 0 (design.md 5.1.1 step 4). */
    INSUFFICIENT_PLATFORM_FUNDS
}
