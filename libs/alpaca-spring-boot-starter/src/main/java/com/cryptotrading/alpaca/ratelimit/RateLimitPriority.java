package com.cryptotrading.alpaca.ratelimit;

import java.util.Locale;

/** Who is calling Alpaca; decides how much of the global bucket the call may use (design.md 5.6). */
public enum RateLimitPriority {

    /** Placing and canceling orders: may use every token. */
    ORDER,

    /** System queries (UNKNOWN recovery, open-order polling): rejected below the system query share. */
    SYSTEM_QUERY,

    /** Reconciliation and history backfill: rejected below the background share. */
    BACKGROUND;

    /** Tag value of the rejection counter. */
    String tag() {
        return name().toLowerCase(Locale.ROOT);
    }
}
