package com.cryptotrading.alpacamock.model.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** Trade update events the mock sends. */
public enum TradeEvent {
    NEW("new"),
    PARTIAL_FILL("partial_fill"),
    FILL("fill"),
    CANCELED("canceled");

    private final String value;

    TradeEvent(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }
}
