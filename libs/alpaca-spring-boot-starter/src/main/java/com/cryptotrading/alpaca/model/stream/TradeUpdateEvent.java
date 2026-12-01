package com.cryptotrading.alpaca.model.stream;

import java.util.Locale;

/**
 * Event types of the trade updates stream, as listed by Alpaca's "Websocket Streaming" page (read
 * 2026-12-02). An event that is not listed becomes {@link #UNRECOGNIZED}; its name and the raw message are
 * kept in {@link TradeUpdate}.
 */
public enum TradeUpdateEvent {
    /** Routed for execution. */
    NEW,
    /** Completely filled. */
    FILL,
    /** Partly filled. */
    PARTIAL_FILL,
    CANCELED,
    /** Lifespan (time in force) ended. */
    EXPIRED,
    DONE_FOR_DAY,
    REPLACED,
    /** Received by Alpaca, not yet routed. */
    ACCEPTED,
    REJECTED,
    /** Received and routed, not yet accepted. */
    PENDING_NEW,
    STOPPED,
    PENDING_CANCEL,
    PENDING_REPLACE,
    CALCULATED,
    SUSPENDED,
    ORDER_REPLACE_REJECTED,
    ORDER_CANCEL_REJECTED,
    UNRECOGNIZED;

    /** The constant for Alpaca's event name, e.g. {@code partial_fill}. */
    public static TradeUpdateEvent of(String name) {
        try {
            return valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return UNRECOGNIZED;
        }
    }
}
