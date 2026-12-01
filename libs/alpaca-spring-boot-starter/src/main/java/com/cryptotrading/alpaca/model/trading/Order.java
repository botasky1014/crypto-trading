package com.cryptotrading.alpaca.model.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** An Alpaca order (Order schema of the Trading API); only the fields the project uses. */
public record Order(
        UUID id,
        String clientOrderId,
        String symbol,
        @Nullable String assetClass,
        OrderSide side,
        OrderType type,
        TimeInForce timeInForce,
        OrderStatus status,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal filledQty,
        @Nullable BigDecimal filledAvgPrice,
        @Nullable BigDecimal limitPrice,
        @Nullable Instant createdAt,
        @Nullable Instant updatedAt,
        @Nullable Instant submittedAt,
        @Nullable Instant filledAt,
        @Nullable Instant canceledAt,
        @Nullable Instant expiredAt,
        @Nullable Instant failedAt) {}
