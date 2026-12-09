package com.cryptotrading.strategy.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * An order event (order.events, design.md 6.2) for the running instances of the order's user and pair.
 *
 * @param eventType OrderAccepted, OrderRejected, OrderFilled, OrderCanceled or OrderExpired
 * @param status order status after the event
 * @param filledQty cumulative filled quantity after the event
 * @param fillQty / fillPrice this fill, only on OrderFilled
 * @param idempotencyKey Idempotency-Key of the order: for a strategy order its signal id (null on events of orders
 *     placed before P7-T06)
 */
public record OrderUpdate(
        String eventType,
        long orderId,
        String clientOrderId,
        String userId,
        String symbol,
        String side,
        String type,
        String source,
        String status,
        BigDecimal filledQty,
        @Nullable BigDecimal fillQty,
        @Nullable BigDecimal fillPrice,
        Instant occurredAt,
        @Nullable String idempotencyKey) {}
