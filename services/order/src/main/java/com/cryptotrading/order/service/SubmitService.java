package com.cryptotrading.order.service;

/** Submits FUNDS_FROZEN orders to Alpaca (design.md 5.3.2, 5.6; P5-T04). */
public interface SubmitService {

    /**
     * Handles the submit messages that are due, on any instance (rows are claimed with {@code SKIP LOCKED}).
     *
     * @return the number of messages claimed
     */
    int dispatchDue();

    /**
     * Submits an UNKNOWN order Alpaca does not know (404 by client_order_id) again, with the same client_order_id
     * (design.md 5.3.4, P5-T07): UNKNOWN to SUBMITTING only while it is still UNKNOWN, then the same outcomes as the
     * first submission. A duplicate client_order_id (Alpaca got the order meanwhile) leaves it UNKNOWN.
     *
     * @return false when nothing was sent (no Alpaca token, or the order is no longer UNKNOWN)
     */
    boolean resubmit(long orderId);
}
