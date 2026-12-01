package com.cryptotrading.alpaca.model.stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** A one-minute bar of the crypto stream ({@code T = "b"}), sent after each minute. */
public record MinuteBar(
        @JsonProperty("S") String symbol,
        @JsonProperty("t") Instant time,
        @JsonProperty("o") BigDecimal open,
        @JsonProperty("h") BigDecimal high,
        @JsonProperty("l") BigDecimal low,
        @JsonProperty("c") BigDecimal close,
        @JsonProperty("v") BigDecimal volume,
        @JsonProperty("n") @Nullable Long tradeCount,
        @JsonProperty("vw") @Nullable BigDecimal vwap) {}
