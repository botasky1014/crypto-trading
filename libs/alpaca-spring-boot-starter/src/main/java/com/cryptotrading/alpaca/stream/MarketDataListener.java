package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;

/** Receives decoded market data; called on the stream's thread, so it must return quickly. */
public interface MarketDataListener {

    default void onTrade(TradeTick trade) {}

    default void onQuote(QuoteTick quote) {}

    default void onOrderbook(OrderbookUpdate orderbook) {}

    default void onBar(MinuteBar bar) {}

    /** A new connection is ready: an order book must be rebuilt from the next reset message. */
    default void onConnected() {}
}
