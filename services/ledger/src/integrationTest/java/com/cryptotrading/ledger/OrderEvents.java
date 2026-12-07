package com.cryptotrading.ledger;

import com.cryptotrading.events.order.OrderEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** order.events messages as the order service writes them (P5-T04), for tests that call the listener directly. */
public final class OrderEvents {

    private OrderEvents() {}

    public static OrderEvent fill(
            long orderId, String userId, String side, String status, String fillQty, String fillPrice) {
        return event(orderId, userId, side, "OrderFilled", status, fillQty, fillPrice);
    }

    public static OrderEvent rejected(long orderId, String userId, String side) {
        return event(orderId, userId, side, "OrderRejected", "REJECTED", null, null);
    }

    public static OrderEvent canceled(long orderId, String userId, String side) {
        return event(orderId, userId, side, "OrderCanceled", "CANCELED", null, null);
    }

    public static OrderEvent accepted(long orderId, String userId, String side) {
        return event(orderId, userId, side, "OrderAccepted", "ACCEPTED", null, null);
    }

    private static OrderEvent event(
            long orderId,
            String userId,
            String side,
            String eventType,
            String status,
            @Nullable String fillQty,
            @Nullable String fillPrice) {
        return OrderEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType(eventType)
                .setOccurredAt(Instant.now())
                .setProducer("order")
                .setOrderId(orderId)
                .setClientOrderId("ct-" + orderId)
                .setUserId(userId)
                .setSymbol("BTC/USD")
                .setSide(side)
                .setType("MARKET")
                .setTif("GTC")
                .setSource("MANUAL")
                .setStatus(status)
                .setQty(new BigDecimal("0.01"))
                .setNotional(null)
                .setLimitPrice(null)
                .setAlpacaOrderId(
                        eventType.equals("OrderRejected")
                                ? null
                                : UUID.randomUUID().toString())
                .setFilledQty(BigDecimal.ZERO)
                .setAvgFillPrice(null)
                .setFillQty(fillQty == null ? null : new BigDecimal(fillQty))
                .setFillPrice(fillPrice == null ? null : new BigDecimal(fillPrice))
                .setRejectReason(eventType.equals("OrderRejected") ? "ALPACA_403" : null)
                .build();
    }
}
