package com.cryptotrading.strategy.service;

import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.strategy.StrategySignal;

/** The order executor (design.md 5.7.2, P7-T09): places the order of each signal and follows its status. */
public interface SignalExecutionService {

    /**
     * Places the signal's order with the signal id as idempotency key (a signal delivered again gets the same order)
     * and records it on the signal. A signal of an instance that is no longer running places no order (SKIPPED). Throws when order or ledger cannot be reached (the message is retried).
     */
    void execute(StrategySignal signal);

    /** Records the status of a strategy order on its signal (order events of other orders are ignored). */
    void track(OrderEvent event);

    /**
     * Requests the cancel of the orders that may still be open of paused and deleted instances (P7-T08) and records
     * their status as order answers it; called again until they are final. Stops at the first answer without a token
     * of the user's bucket.
     *
     * @return how many orders were asked about
     */
    int cancelOrdersOfInactiveInstances(int limit);
}
