package com.cryptotrading.alpacamock.model.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;

/** Best bid and offer of the market data API. */
public record QuoteDto(
        BigDecimal bp,
        BigDecimal bs,
        BigDecimal ap,
        // "as" is a Java keyword.
        @JsonProperty("as") BigDecimal askSize,
        Instant t) {}
