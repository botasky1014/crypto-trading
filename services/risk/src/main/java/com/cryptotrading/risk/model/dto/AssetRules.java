package com.cryptotrading.risk.model.dto;

import com.cryptotrading.risk.model.enums.AssetStatus;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * The rules of a trading pair, as market-data publishes them in Redis {@code md:assets} (JSON of its
 * {@code AssetResponse}; risk keeps its own copy of the fields it reads, design.md 11.2).
 *
 * @param minOrderSize smallest quantity in the base asset (Alpaca adjusts it with the price)
 * @param minOrderNotional smallest buy amount in USD; {@code null} when unknown
 */
public record AssetRules(
        String symbol,
        AssetStatus status,
        BigDecimal minOrderSize,
        BigDecimal qtyIncrement,
        BigDecimal priceIncrement,
        @Nullable BigDecimal minOrderNotional) {}
