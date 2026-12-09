package com.cryptotrading.account.model.enums;

/** The steps of an account reset in order (design.md 5.1.2, P6-T07); {@link #DONE} after the last. */
public enum ResetStep {
    /** Redis account:status:{userId} = RESETTING and the profile RESETTING: order rejects the user's orders. */
    SET_STATUS,
    /** order cancels every open order of the user; wait until none is open. */
    CANCEL_ORDERS,
    /** Market sells of every non-USD balance large enough to sell, in rounds; wait for the fills to settle. */
    SELL_ASSETS,
    /** ledger: what is left to PLATFORM (DUST), USD back (RECLAIM), the opening USD again (ALLOCATE). */
    LEDGER_RESET,
    /** strategy pauses the user's strategies; skipped while strategy is not deployed (until P7-T09). */
    PAUSE_STRATEGIES,
    /** Clear the status, notify the user (user:notice RESET_DONE), mark the reset done. */
    FINISH,
    DONE;

    public ResetStep next() {
        return switch (this) {
            case SET_STATUS -> CANCEL_ORDERS;
            case CANCEL_ORDERS -> SELL_ASSETS;
            case SELL_ASSETS -> LEDGER_RESET;
            case LEDGER_RESET -> PAUSE_STRATEGIES;
            case PAUSE_STRATEGIES -> FINISH;
            case FINISH, DONE -> DONE;
        };
    }
}
