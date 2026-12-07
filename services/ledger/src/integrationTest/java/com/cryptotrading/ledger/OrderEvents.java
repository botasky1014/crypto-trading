package com.cryptotrading.ledger;

import com.cryptotrading.events.order.OrderEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** order.events messages as the order service writes them (P5-T04), for tests that call the listener directly. */
public final class OrderEvents {

    private OrderEvents() {}

    /**
     * OrderFilled of one execution.
     *
     * @param filledQty the order's cumulative fill after the event (ahead of the fills when they came out of order)
     */
    public static OrderEvent fill(
            long orderId,
            String userId,
            String side,
            String status,
            String fillQty,
            String fillPrice,
            String filledQty) {
        return event(orderId, userId, side, "OrderFilled", status, fillQty, fillPrice, filledQty);
    }

    public static OrderEvent rejected(long orderId, String userId, String side) {
        return event(orderId, userId, side, "OrderRejected", "REJECTED", null, null, "0");
    }

    public static OrderEvent canceled(long orderId, String userId, String side, String filledQty) {
        return event(orderId, userId, side, "OrderCanceled", "CANCELED", null, null, filledQty);
    }

    public static OrderEvent accepted(long orderId, String userId, String side) {
        return event(orderId, userId, side, "OrderAccepted", "ACCEPTED", null, null, "0");
    }

    private static OrderEvent event(
            long orderId,
            String userId,
            String side,
            String eventType,
            String status,
            @Nullable String fillQty,
            @Nullable String fillPrice,
            String filledQty) {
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
                .setFilledQty(new BigDecimal(filledQty).setScale(18))
                .setAvgFillPrice(null)
                .setFillQty(fillQty == null ? null : new BigDecimal(fillQty))
                .setFillPrice(fillPrice == null ? null : new BigDecimal(fillPrice))
                .setRejectReason(eventType.equals("OrderRejected") ? "ALPACA_403" : null)
                .build();
    }
}
