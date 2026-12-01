package com.cryptotrading.alpaca.model.trading;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Time in force; crypto orders only support {@code gtc} and {@code ioc} (design.md 2.1). */
public enum TimeInForce {
    @JsonProperty("gtc")
    GTC,
    @JsonProperty("ioc")
    IOC,
    /** A value this client does not know (read only). */
    @JsonEnumDefaultValue
    UNRECOGNIZED
}
