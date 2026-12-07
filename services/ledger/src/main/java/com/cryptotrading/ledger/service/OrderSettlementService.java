package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.OrderUpdate;

/** Books what order reports on {@code order.events}: fills, fees and the release of final orders (design.md 5.4.4). */
public interface OrderSettlementService {

    /**
     * One event, once (deduplicated by event id), in one transaction: a fill is settled against the order's freeze
     * and the estimated fee is charged from the received asset; a final order releases what is still frozen.
     *
     * @return false when the event was handled before
     */
    boolean apply(OrderUpdate update);
}
