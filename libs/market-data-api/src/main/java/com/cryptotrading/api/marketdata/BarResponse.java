package com.cryptotrading.api.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One bar of {@code GET /api/market/{symbol}/bars} and of the internal {@code GET /internal/market/{symbol}/bars}.
 *
 * @param time start of the bar (inclusive), UTC
 * @param volume traded volume in the base asset
 * @param vwap volume-weighted average price, null when unknown
 * @param tradeCount number of trades, null when unknown
 */
public record BarResponse(
        Instant time,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        BigDecimal volume,
        @Nullable BigDecimal vwap,
        @Nullable Long tradeCount) {}
