package com.cryptotrading.alpaca.model.marketdata;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

/** Latest order book snapshot of one symbol. */
public record Orderbook(
        @JsonProperty("t") Instant time,
        @JsonProperty("b") List<PriceLevel> bids,
        @JsonProperty("a") List<PriceLevel> asks) {}
