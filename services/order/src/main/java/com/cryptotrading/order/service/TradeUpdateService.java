package com.cryptotrading.order.service;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;

/** Trade updates of the platform account (design.md 5.3.5, P5-T06). */
public interface TradeUpdateService {

    /**
     * Finds the local order by client_order_id ({@code ct-} + id) and moves it forward: {@code new} accepts,
     * {@code partial_fill} / {@code fill} record the execution and the cumulative fill, {@code canceled} /
     * {@code expired} / {@code rejected} finish the order. Safe to call again with the same update.
     */
    TradeUpdateOutcome handle(TradeUpdate update);
}
