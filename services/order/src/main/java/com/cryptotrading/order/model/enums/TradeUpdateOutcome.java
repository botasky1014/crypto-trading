package com.cryptotrading.order.model.enums;

/** What a trade update did to the local order (P5-T06); tag {@code outcome} of {@code order_trade_updates_total}. */
public enum TradeUpdateOutcome {
    /** The order changed (status, cumulative fill) or a new execution was recorded. */
    APPLIED,
    /** Nothing new: a repeated update, or one the order is already past (an out-of-order status update). */
    STALE,
    /** An event type the order does not act on (pending_new, accepted, done_for_day, ...). */
    IGNORED,
    /** The client_order_id has no {@code ct-} prefix: not an order of this platform. */
    FOREIGN,
    /** A {@code ct-} order that is not in the database. */
    UNKNOWN_ORDER,
    /** The update could not be applied (e.g. a fill without execution id, or an error). */
    FAILED
}
