package com.cryptotrading.order.model.dto;

import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * An order as the API returns it. A rejected order is an order too: {@code status} REJECTED_LOCAL / REJECTED and
 * {@code rejectReason} the code (a risk rule such as {@code R04}, a ledger code such as {@code INSUFFICIENT_BALANCE},
 * or order's own, see RejectReason).
 */
public record OrderResponse(
        long orderId,
        String clientOrderId,
        String symbol,
        OrderSide side,
        OrderType type,
        TimeInForce tif,
        OrderSource source,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        OrderStatus status,
        BigDecimal filledQty,
        @Nullable BigDecimal avgFillPrice,
        @Nullable String rejectReason,
        Instant createdAt) {}
