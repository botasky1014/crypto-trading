package com.cryptotrading.alpaca.model.trading;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Order side. */
public enum OrderSide {
    @JsonProperty("buy")
    BUY,
    @JsonProperty("sell")
    SELL
}
