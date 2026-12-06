package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.model.Decimals;
import com.cryptotrading.alpacamock.model.dto.OrderDto;
import com.cryptotrading.alpacamock.model.enums.OrderSide;
import com.cryptotrading.alpacamock.model.enums.OrderStatus;
import com.cryptotrading.alpacamock.model.enums.OrderType;
import com.cryptotrading.alpacamock.model.enums.TimeInForce;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Mutable state of one order inside the exchange (guarded by the exchange lock). */
final class MockOrder {

    final UUID id;
    final String clientOrderId;
    final String symbol;
    final String assetId;
    final OrderSide side;
    final OrderType type;
    final TimeInForce timeInForce;
    final @Nullable BigDecimal qty;
    final @Nullable BigDecimal notional;
    final @Nullable BigDecimal limitPrice;
    final Instant createdAt;
    /** Sequence number for time priority and stable sorting. */
    final long sequence;

    OrderStatus status = OrderStatus.PENDING_NEW;
    BigDecimal filledQty = BigDecimal.ZERO;
    /** Sum of qty * price of all fills. */
    BigDecimal filledValue = BigDecimal.ZERO;
    /** Cash (buy) still blocked for this order. */
    BigDecimal reservedCash = BigDecimal.ZERO;
    /** Asset quantity (sell) still blocked for this order. */
    BigDecimal reservedQty = BigDecimal.ZERO;

    Instant updatedAt;

    @Nullable
    Instant filledAt;

    @Nullable
    Instant canceledAt;

    MockOrder(
            UUID id,
            String clientOrderId,
            String symbol,
            String assetId,
            OrderSide side,
            OrderType type,
            TimeInForce timeInForce,
            @Nullable BigDecimal qty,
            @Nullable BigDecimal notional,
            @Nullable BigDecimal limitPrice,
            Instant createdAt,
            long sequence) {
        this.id = id;
        this.clientOrderId = clientOrderId;
        this.symbol = symbol;
        this.assetId = assetId;
        this.side = side;
        this.type = type;
        this.timeInForce = timeInForce;
        this.qty = qty;
        this.notional = notional;
        this.limitPrice = limitPrice;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        this.sequence = sequence;
    }

    boolean isOpen() {
        return status.isOpen();
    }

    /** Quantity still to fill; null for a notional order. */
    @Nullable
    BigDecimal remainingQty() {
        return qty == null ? null : qty.subtract(filledQty);
    }

    /** Quote amount still to spend or receive; null for a quantity order. */
    @Nullable
    BigDecimal remainingNotional() {
        return notional == null ? null : notional.subtract(filledValue);
    }

    @Nullable
    BigDecimal averagePrice() {
        return filledQty.signum() == 0 ? null : filledValue.divide(filledQty, MathContext.DECIMAL64);
    }

    OrderDto toDto() {
        return toDto(status, filledQty);
    }

    /** As in the response of {@code POST /v2/orders}: accepted, nothing filled yet. */
    OrderDto toAcceptedDto() {
        return new OrderDto(
                id,
                clientOrderId,
                createdAt,
                createdAt,
                createdAt,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                assetId,
                symbol,
                "crypto",
                Decimals.strOrNull(notional),
                Decimals.strOrNull(qty),
                "0",
                null,
                "",
                type,
                type,
                side,
                timeInForce,
                Decimals.strOrNull(limitPrice),
                null,
                OrderStatus.PENDING_NEW,
                false,
                null,
                null,
                null,
                null);
    }

    private OrderDto toDto(OrderStatus shownStatus, BigDecimal shownFilledQty) {
        BigDecimal average = averagePrice();
        return new OrderDto(
                id,
                clientOrderId,
                createdAt,
                updatedAt,
                createdAt,
                filledAt,
                null,
                canceledAt,
                null,
                null,
                null,
                null,
                assetId,
                symbol,
                "crypto",
                Decimals.strOrNull(notional),
                Decimals.strOrNull(qty),
                Decimals.str(shownFilledQty),
                average == null ? null : Decimals.str(average),
                "",
                type,
                type,
                side,
                timeInForce,
                Decimals.strOrNull(limitPrice),
                null,
                shownStatus,
                false,
                null,
                null,
                null,
                null);
    }
}
