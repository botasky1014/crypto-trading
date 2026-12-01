package com.cryptotrading.alpaca.model.trading;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Order type. The project only places market and limit orders (design.md 2.1). */
public enum OrderType {
    @JsonProperty("market")
    MARKET,
    @JsonProperty("limit")
    LIMIT,
    @JsonProperty("stop_limit")
    STOP_LIMIT,
    /** A type this client does not know (read only). */
    @JsonEnumDefaultValue
    UNRECOGNIZED
}
