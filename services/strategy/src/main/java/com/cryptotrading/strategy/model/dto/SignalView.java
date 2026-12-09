package com.cryptotrading.strategy.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /api/strategies/{id}/signals}: one signal of an instance, newest first.
 *
 * @param id deterministic signal ID, the Idempotency-Key of its order
 * @param action what the strategy decided, e.g. BUY, SELL
 * @param orderId the order placed for it, once placed
 */
public record SignalView(
        String id,
        String action,
        @Nullable String side,
        @Nullable String orderType,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        @Nullable String reason,
        Instant triggeredAt,
        @Nullable Long orderId,
        @Nullable String orderStatus) {}
