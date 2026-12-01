package com.cryptotrading.alpaca.model.marketdata;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;

/** One bar of {@code GET /v1beta3/crypto/us/bars}. */
public record Bar(
        @JsonProperty("t") Instant time,
        @JsonProperty("o") BigDecimal open,
        @JsonProperty("h") BigDecimal high,
        @JsonProperty("l") BigDecimal low,
        @JsonProperty("c") BigDecimal close,
        @JsonProperty("v") BigDecimal volume,
        @JsonProperty("n") long tradeCount,
        @JsonProperty("vw") BigDecimal vwap) {}
