package com.cryptotrading.alpaca.model.stream;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;

/** Best bid and ask of the crypto stream ({@code T = "q"}); sizes are in the base asset. */
public record QuoteTick(
        @JsonProperty("S") String symbol,
        @JsonProperty("t") Instant time,
        @JsonProperty("bp") BigDecimal bidPrice,
        @JsonProperty("bs") BigDecimal bidSize,
        @JsonProperty("ap") BigDecimal askPrice,
        @JsonProperty("as") BigDecimal askSize) {}
