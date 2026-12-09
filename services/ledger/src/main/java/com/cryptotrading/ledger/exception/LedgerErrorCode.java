package com.cryptotrading.ledger.exception;

import com.cryptotrading.common.core.error.ErrorCode;

/** Business errors of the ledger (codes are part of the API contract, never rename them). */
public enum LedgerErrorCode implements ErrorCode {
    /** A user's available or frozen balance is too small for the posting (invariant 2). */
    INSUFFICIENT_BALANCE(409),
    /** PLATFORM has too little of the asset (allocation, reclaim of a negative reconcile diff, ...). */
    INSUFFICIENT_PLATFORM_FUNDS(409),
    /** ledger has no balances of the user: the account was never opened (admin top-up of an unknown id). */
    ACCOUNT_NOT_FOUND(404),
    /** The account cannot be used here (e.g. PLATFORM where a user is expected). */
    INVALID_ACCOUNT(400),
    /** Zero, negative where not allowed, or more than 18 decimal places. */
    INVALID_AMOUNT(400),
    /** The entries of a posting do not sum to 0 per asset (invariant 1); a programming error. */
    UNBALANCED_POSTING(500),
    /** The order already has a freeze with different parameters. */
    FREEZE_CONFLICT(409),
    /** No freeze for the order. */
    FREEZE_NOT_FOUND(404),
    /** The freeze is closed or of another asset, so it cannot be settled. */
    FREEZE_NOT_USABLE(409),
    /** Another reconciliation run holds the lock; try again shortly. */
    RECONCILE_RUNNING(409),
    /** No reconciliation difference with this id. */
    RECONCILE_DIFF_NOT_FOUND(404),
    /** The difference was confirmed or resolved already. */
    RECONCILE_DIFF_NOT_OPEN(409),
    /** An account reset found frozen balances: the reset's orders are not settled yet; try again shortly (P6-T07). */
    RESET_NOT_READY(409);

    private final int httpStatus;

    LedgerErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    @Override
    public int httpStatus() {
        return httpStatus;
    }
}
