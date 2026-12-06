package com.cryptotrading.alpacamock.model.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** The order statuses the mock produces (a subset of Alpaca's). */
public enum OrderStatus {
    PENDING_NEW("pending_new", true),
    NEW("new", true),
    PARTIALLY_FILLED("partially_filled", true),
    FILLED("filled", false),
    CANCELED("canceled", false);

    private final String value;
    private final boolean open;

    OrderStatus(String value, boolean open) {
        this.value = value;
        this.open = open;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public boolean isOpen() {
        return open;
    }
}
