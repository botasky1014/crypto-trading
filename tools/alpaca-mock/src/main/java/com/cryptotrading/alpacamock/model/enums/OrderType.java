package com.cryptotrading.alpacamock.model.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** Order types of crypto spot orders that the mock executes (stop_limit is rejected). */
public enum OrderType {
    MARKET("market"),
    LIMIT("limit");

    private final String value;

    OrderType(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public static OrderType parse(String value) {
        for (OrderType type : values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        throw new IllegalArgumentException("invalid order type: " + value);
    }
}
