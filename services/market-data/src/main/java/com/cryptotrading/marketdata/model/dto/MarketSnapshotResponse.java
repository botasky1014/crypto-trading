package com.cryptotrading.marketdata.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Last price, 24-hour change and order book of one pair ({@code GET /api/market/{symbol}/snapshot}), read from Redis
 * ({@code md:last:{symbol}}, {@code md:book:{symbol}:bids/asks}).
 *
 * @param symbol Alpaca format, e.g. {@code BTC/USD}
 * @param price last trade price, null before the first trade
 * @param time time of the last trade
 * @param open24h reference price 24 hours before {@code time} (close of the minute bar then; the first open
 *     when there is less than 24 hours of history)
 * @param change24h {@code price - open24h}
 * @param changePercent24h {@code change24h / open24h * 100}, 4 decimals
 * @param bids best bids first
 * @param asks best asks first
 */
public record MarketSnapshotResponse(
        String symbol,
        @Nullable BigDecimal price,
        @Nullable Instant time,
        @Nullable BigDecimal open24h,
        @Nullable BigDecimal change24h,
        @Nullable BigDecimal changePercent24h,
        List<PriceLevelResponse> bids,
        List<PriceLevelResponse> asks) {}
