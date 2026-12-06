package com.cryptotrading.alpacamock.model.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** The two WebSocket streams, as named in {@code POST /admin/faults/disconnect}. */
public enum StreamName {
    MARKET_DATA("market-data"),
    TRADE_UPDATES("trade-updates"),
    ALL("all");

    private final String value;

    StreamName(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }
}
