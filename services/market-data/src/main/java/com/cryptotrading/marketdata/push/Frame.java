package com.cryptotrading.marketdata.push;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One message to browsers, serialized once and shared by every connection that receives it.
 *
 * @param channel e.g. {@code ticker:BTC/USD}; for replies the operation, e.g. {@code pong}
 * @param json the complete message
 * @param kind decides how the message is coalesced
 * @param symbol pair of a market message, for the latency metric
 * @param sourceTime Alpaca's time of the data, for the latency metric
 */
record Frame(
        String channel,
        String json,
        Kind kind,
        @Nullable String symbol,
        @Nullable Instant sourceTime) {

    enum Kind {
        /** Coalesced: only the latest per channel, at most once per ticker interval. */
        TICKER,
        /** Coalesced like {@link #TICKER}. */
        BARS,
        /** Coalesced: only the latest per channel, at most once per book interval. */
        BOOK,
        /** Every message is delivered, in order (private notifications). */
        USER,
        /** Every message is delivered, in order (pong, errors). */
        CONTROL
    }

    /** The same message without the source time: it is not counted in the latency metric (e.g. a cached value). */
    Frame unmeasured() {
        return sourceTime == null ? this : new Frame(channel, json, kind, symbol, null);
    }

    static Frame control(String op, String json) {
        return new Frame(op, json, Kind.CONTROL, null, null);
    }
}
