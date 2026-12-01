package com.cryptotrading.alpaca.model.trading;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * A tradable asset ({@code GET /v2/assets}). For crypto, {@code symbol} is a pair such as {@code BTC/USD}
 * and the three precision fields are set.
 */
public record Asset(
        String id,
        @JsonProperty("class") String assetClass,
        String exchange,
        String symbol,
        @Nullable String name,
        String status,
        boolean tradable,
        boolean fractionable,
        // Smallest order quantity, e.g. 0.0001 BTC.
        @Nullable BigDecimal minOrderSize,
        // Quantity step.
        @Nullable BigDecimal minTradeIncrement,
        // Price step.
        @Nullable BigDecimal priceIncrement) {}
