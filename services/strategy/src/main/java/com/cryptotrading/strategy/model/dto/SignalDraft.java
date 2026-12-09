package com.cryptotrading.strategy.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A trading decision of a running instance, before it is stored (design.md 5.7.2). The id is derived from the
 * instance, {@code triggeredAt} and {@code action}, so deciding the same thing again yields the same signal.
 *
 * @param action what the strategy decided, e.g. BUY, SELL
 * @param side BUY / SELL; null for decisions without an order
 * @param orderType MARKET / LIMIT
 * @param qty quantity in the base asset (sells); for a sell of the whole position the executor caps it at the
 *     user's available balance (P7-T09)
 * @param notional amount in the quote asset (market buys)
 * @param reason why, in English
 * @param triggeredAt the market time of the decision, e.g. the close of the bar that triggered it
 */
public record SignalDraft(
        String action,
        @Nullable String side,
        @Nullable String orderType,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        String reason,
        Instant triggeredAt) {}
