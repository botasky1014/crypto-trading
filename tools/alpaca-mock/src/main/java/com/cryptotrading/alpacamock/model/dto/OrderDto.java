package com.cryptotrading.alpacamock.model.dto;

import com.cryptotrading.alpacamock.model.enums.OrderSide;
import com.cryptotrading.alpacamock.model.enums.OrderStatus;
import com.cryptotrading.alpacamock.model.enums.OrderType;
import com.cryptotrading.alpacamock.model.enums.TimeInForce;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** Alpaca's Order object, with every documented field (unused ones are null, as in Alpaca's responses). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OrderDto(
        UUID id,
        String clientOrderId,
        Instant createdAt,
        Instant updatedAt,
        Instant submittedAt,
        @Nullable Instant filledAt,
        @Nullable Instant expiredAt,
        @Nullable Instant canceledAt,
        @Nullable Instant failedAt,
        @Nullable Instant replacedAt,
        @Nullable UUID replacedBy,
        @Nullable UUID replaces,
        String assetId,
        String symbol,
        String assetClass,
        @Nullable String notional,
        @Nullable String qty,
        String filledQty,
        @Nullable String filledAvgPrice,
        String orderClass,
        OrderType orderType,
        OrderType type,
        OrderSide side,
        TimeInForce timeInForce,
        @Nullable String limitPrice,
        @Nullable String stopPrice,
        OrderStatus status,
        boolean extendedHours,
        @Nullable List<OrderDto> legs,
        @Nullable String trailPercent,
        @Nullable String trailPrice,
        @Nullable String hwm) {}
