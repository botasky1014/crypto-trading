package com.cryptotrading.order.statemachine;

/** How the status update of a transition is protected against stale and concurrent writers. */
public enum TransitionGuard {
    /**
     * The normal case: {@code WHERE id = ? AND version = ? AND status_rank < rank(target)}. The status only moves
     * forward, so an old or repeated report finds the order already further and changes nothing.
     */
    FORWARD,
    /**
     * UNKNOWN to SUBMITTING, the one move back (decided 2026-12-07, P5-T02): {@code WHERE id = ? AND version = ? AND
     * status = 'UNKNOWN'}. Only the recovery job uses it, after Alpaca answered 404 for the client_order_id; if a
     * report moved the order on in the meantime, nothing changes.
     */
    EXACT_STATUS,
    /**
     * PARTIALLY_FILLED to PARTIALLY_FILLED (decided 2026-12-07, P5-T02): the status stays, only the fill advances,
     * {@code WHERE id = ? AND version = ? AND status = 'PARTIALLY_FILLED' AND filled_qty < <new cumulative qty>}.
     */
    FILL_PROGRESS
}
