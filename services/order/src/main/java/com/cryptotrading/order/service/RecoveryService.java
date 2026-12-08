package com.cryptotrading.order.service;

/**
 * Orders whose fate is not known locally (design.md 5.3.4, 5.3.5; P5-T07). Each method handles one batch; the jobs
 * call them under ShedLock, so one instance at a time.
 */
public interface RecoveryService {

    /**
     * Asks Alpaca for the UNKNOWN orders by client_order_id: found → brought up to Alpaca's status; 404 → submitted
     * again with the same client_order_id; anything else → asked again next round.
     *
     * @return the number of orders handled
     */
    int recoverUnknown();

    /**
     * Asks Alpaca for open orders (ACCEPTED / PARTIALLY_FILLED / CANCEL_REQUESTED) without a change for a while and
     * applies what the trade updates missed, including fills (one recovered fill for the difference).
     *
     * @return the number of orders handled
     */
    int pollOpenOrders();

    /**
     * Releases the freeze of NEW orders stuck after an unknown freeze outcome and rejects them locally
     * ({@code LEDGER_UNAVAILABLE}); an order whose freeze cannot be released yet stays NEW for the next round.
     *
     * @return the number of orders rejected
     */
    int releaseStuckNew();

    /** Reads the orders per status into {@code order_status_current} and {@code order_unknown_current}. */
    void refreshGauges();
}
