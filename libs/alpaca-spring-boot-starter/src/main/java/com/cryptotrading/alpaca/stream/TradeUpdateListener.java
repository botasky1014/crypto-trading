package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;

/** Receives trade updates; called on the stream's thread, so it must return quickly. */
@FunctionalInterface
public interface TradeUpdateListener {

    void onTradeUpdate(TradeUpdate update);
}
