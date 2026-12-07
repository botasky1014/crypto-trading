package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.model.trading.Order;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.OrderStatus;
import com.cryptotrading.alpaca.model.trading.OrderType;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Alpaca orders as {@code GET /v2/orders:by_client_order_id} returns them, for the unit tests. */
final class AlpacaOrders {

    static final UUID ALPACA_ID = UUID.fromString("0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f");

    private AlpacaOrders() {}

    /** A limit buy of 0.01 BTC at 50000. */
    static Order of(String clientOrderId, OrderStatus status, String filledQty, @Nullable String avgPrice) {
        return new Order(
                ALPACA_ID,
                clientOrderId,
                "BTC/USD",
                "crypto",
                OrderSide.BUY,
                OrderType.LIMIT,
                TimeInForce.GTC,
                status,
                new BigDecimal("0.01"),
                null,
                new BigDecimal(filledQty),
                avgPrice == null ? null : new BigDecimal(avgPrice),
                new BigDecimal("50000"),
                Instant.parse("2026-12-08T09:59:00Z"),
                null,
                null,
                avgPrice == null ? null : Instant.parse("2026-12-08T09:59:30Z"),
                null,
                null,
                null);
    }
}
