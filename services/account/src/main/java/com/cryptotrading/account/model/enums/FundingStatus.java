package com.cryptotrading.account.model.enums;

/**
 * Whether the user got the opening USD (design.md 5.1.1). Returned by {@code GET /api/me}; the frontend shows a
 * notice for INSUFFICIENT_PLATFORM_FUNDS. Part of the API contract, never rename.
 */
public enum FundingStatus {
    /** Not funded yet: ledger was not reached; tried again on the next visit. */
    PENDING,
    FUNDED,
    /** PLATFORM had too little USD; an admin tops the user up (P4-T06). */
    INSUFFICIENT_PLATFORM_FUNDS
}
