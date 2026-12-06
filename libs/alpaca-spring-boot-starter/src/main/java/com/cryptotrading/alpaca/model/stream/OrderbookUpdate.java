package com.cryptotrading.alpaca.model.stream;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Order book message of the crypto stream ({@code T = "o"}).
 *
 * @param reset true when the message holds the whole book (the first one after subscribing): the
 *     receiver replaces its book; otherwise the levels are changes, and a level of size 0 is removed.
 *     An update may leave {@code r} out, which means false (P2-T07).
 */
public record OrderbookUpdate(
        String symbol, Instant time, List<PriceLevel> bids, List<PriceLevel> asks, boolean reset) {

    @JsonCreator
    OrderbookUpdate(
            @JsonProperty("S") String symbol,
            @JsonProperty("t") Instant time,
            @JsonProperty("b") List<PriceLevel> bids,
            @JsonProperty("a") List<PriceLevel> asks,
            @JsonProperty("r") @Nullable Boolean reset) {
        this(symbol, time, bids, asks, Boolean.TRUE.equals(reset));
    }
}
