package com.cryptotrading.strategy.service;

import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.strategy.StrategySignal;

/** The order executor (design.md 5.7.2, P7-T09): places the order of each signal and follows its status. */
public interface SignalExecutionService {

    /**
     * Places the signal's order with the signal id as idempotency key (a signal delivered again gets the same order)
     * and records it on the signal. Throws when order or ledger cannot be reached (the message is retried).
     */
    void execute(StrategySignal signal);

    /** Records the status of a strategy order on its signal (order events of other orders are ignored). */
    void track(OrderEvent event);
}
