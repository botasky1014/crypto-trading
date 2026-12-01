package com.cryptotrading.alpaca.model.stream;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

/**
 * Order book message of the crypto stream ({@code T = "o"}).
 *
 * @param reset true when the message holds the whole book (the first one after subscribing): the
 *     receiver replaces its book; otherwise the levels are changes, and a level of size 0 is removed
 */
public record OrderbookUpdate(
        @JsonProperty("S") String symbol,
        @JsonProperty("t") Instant time,
        @JsonProperty("b") List<PriceLevel> bids,
        @JsonProperty("a") List<PriceLevel> asks,
        @JsonProperty("r") boolean reset) {}
