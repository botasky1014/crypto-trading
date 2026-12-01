package com.cryptotrading.alpaca.model.stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A trade of the crypto stream ({@code T = "t"}).
 *
 * @param takerSide {@code B} when the buyer took liquidity, {@code S} when the seller did
 */
public record TradeTick(
        @JsonProperty("S") String symbol,
        @JsonProperty("t") Instant time,
        @JsonProperty("p") BigDecimal price,
        @JsonProperty("s") BigDecimal size,
        @JsonProperty("i") long id,
        @JsonProperty("tks") @Nullable String takerSide) {}
