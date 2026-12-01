package com.cryptotrading.alpaca.model.marketdata;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/** One price level of an order book; size is in the base asset. */
public record PriceLevel(
        @JsonProperty("p") BigDecimal price,
        @JsonProperty("s") BigDecimal size) {}
