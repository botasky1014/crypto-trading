package com.cryptotrading.alpaca.model.marketdata;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;

/** Latest best bid / ask of one symbol; sizes are in the base asset. */
public record Quote(
        @JsonProperty("t") Instant time,
        @JsonProperty("bp") BigDecimal bidPrice,
        @JsonProperty("bs") BigDecimal bidSize,
        @JsonProperty("ap") BigDecimal askPrice,
        @JsonProperty("as") BigDecimal askSize) {}
