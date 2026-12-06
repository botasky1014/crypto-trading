package com.cryptotrading.marketdata.model.dto;

import com.cryptotrading.marketdata.model.enums.AssetStatus;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * A trading pair and its precision rules ({@code GET /api/assets}). Also the value of the asset cache
 * (Caffeine and Redis {@code md:assets}).
 *
 * @param symbol Alpaca format, e.g. {@code BTC/USD} (in URL paths: {@code BTC-USD})
 * @param minOrderSize smallest order quantity in the base asset; Alpaca adjusts it with the price
 * @param qtyIncrement quantity step: quantities are truncated to a multiple of it
 * @param priceIncrement price step: limit prices are truncated to a multiple of it
 * @param minOrderNotional smallest buy order amount in USD
 * @param updatedAt when the rules last changed
 */
public record AssetResponse(
        String symbol,
        AssetStatus status,
        BigDecimal minOrderSize,
        BigDecimal qtyIncrement,
        BigDecimal priceIncrement,
        BigDecimal minOrderNotional,
        Instant updatedAt) {}
