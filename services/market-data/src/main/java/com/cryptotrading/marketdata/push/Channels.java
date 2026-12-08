package com.cryptotrading.marketdata.push;

import com.cryptotrading.marketdata.model.enums.BarTimeframe;
import java.util.Collection;
import java.util.List;

/**
 * Channel names of the browser protocol (design.md 7.3): {@code ticker:<symbol>}, {@code book:<symbol>}, {@code
 * trades:<symbol>}, {@code bars:<symbol>:<tf>} and the private {@code user:*} channels, which every connection receives without subscribing.
 * Symbols are in Alpaca format, e.g. {@code BTC/USD}.
 */
final class Channels {

    static final String TICKER = "ticker:";
    static final String BOOK = "book:";
    static final String TRADES = "trades:";
    static final String BARS = "bars:";
    static final String USER = "user:";
    /** The user's balances after a ledger posting (P4-T05), one message per changed asset. */
    static final String USER_BALANCES = "user:balances";
    /** The user's order changes reported by Alpaca (P5-T09), one message per order event. */
    static final String USER_ORDERS = "user:orders";

    /**
     * Timeframes with live bars: minute bars and the Kafka Streams aggregates. Daily bars are a continuous aggregate in
     * the database and are not pushed.
     */
    static final List<BarTimeframe> PUSHED_TIMEFRAMES =
            List.of(BarTimeframe.M1, BarTimeframe.M5, BarTimeframe.M15, BarTimeframe.H1);

    private Channels() {}

    static String ticker(String symbol) {
        return TICKER + symbol;
    }

    static String book(String symbol) {
        return BOOK + symbol;
    }

    static String trades(String symbol) {
        return TRADES + symbol;
    }

    static String bars(String symbol, BarTimeframe timeframe) {
        return BARS + symbol + ":" + timeframe.code();
    }

    /** Whether a client may subscribe to {@code channel}: a market channel of one of the {@code symbols}. */
    static boolean isSubscribable(String channel, Collection<String> symbols) {
        if (channel.startsWith(TICKER)) {
            return symbols.contains(channel.substring(TICKER.length()));
        }
        if (channel.startsWith(BOOK)) {
            return symbols.contains(channel.substring(BOOK.length()));
        }
        if (channel.startsWith(TRADES)) {
            return symbols.contains(channel.substring(TRADES.length()));
        }
        if (channel.startsWith(BARS)) {
            String rest = channel.substring(BARS.length());
            int colon = rest.lastIndexOf(':');
            if (colon < 0 || !symbols.contains(rest.substring(0, colon))) {
                return false;
            }
            String code = rest.substring(colon + 1);
            return PUSHED_TIMEFRAMES.stream().anyMatch(tf -> tf.code().equals(code));
        }
        return false;
    }
}
