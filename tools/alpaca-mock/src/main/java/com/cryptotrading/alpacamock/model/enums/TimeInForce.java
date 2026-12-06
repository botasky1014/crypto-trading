package com.cryptotrading.alpacamock.model.enums;

import com.fasterxml.jackson.annotation.JsonValue;

/** Crypto orders support gtc and ioc only. */
public enum TimeInForce {
    GTC("gtc"),
    IOC("ioc");

    private final String value;

    TimeInForce(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public static TimeInForce parse(String value) {
        for (TimeInForce tif : values()) {
            if (tif.value.equals(value)) {
                return tif;
            }
        }
        throw new IllegalArgumentException("invalid time_in_force: " + value);
    }
}
