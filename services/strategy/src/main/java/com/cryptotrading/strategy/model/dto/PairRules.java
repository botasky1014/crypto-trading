package com.cryptotrading.strategy.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Trading rules of an active pair, as market-data stores them in {@code md:assets}. */
public record PairRules(
        String symbol,
        BigDecimal minOrderSize,
        BigDecimal qtyIncrement,
        BigDecimal priceIncrement,
        @Nullable BigDecimal minOrderNotional) {}
