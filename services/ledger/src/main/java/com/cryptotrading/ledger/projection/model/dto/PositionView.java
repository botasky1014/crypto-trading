package com.cryptotrading.ledger.projection.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * One holding of {@code GET /api/portfolio}. USD is listed too (price 1, no profit).
 *
 * @param qty available + frozen
 * @param avgCost USD paid per unit (moving weighted average, fees included)
 * @param cost USD paid for {@code qty}
 * @param price last trade price in USD; null when market-data has none yet
 * @param value {@code qty × price}; the cost without a price
 * @param share part of the total value, 0–1 (4 decimals)
 * @param unrealizedPnl {@code value − cost}; null without a price
 * @param unrealizedPnlPercent {@code unrealizedPnl / cost × 100} (2 decimals); null without a price or cost
 */
public record PositionView(
        String asset,
        BigDecimal qty,
        BigDecimal avgCost,
        BigDecimal cost,
        @Nullable BigDecimal price,
        BigDecimal value,
        BigDecimal share,
        @Nullable BigDecimal unrealizedPnl,
        @Nullable BigDecimal unrealizedPnlPercent) {}
