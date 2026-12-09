package com.cryptotrading.order.converter;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderEventType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Order entity (after its status change) to the {@code order.events} message. */
public final class OrderEventConverter {

    private OrderEventConverter() {}

    /** An event without a fill (accepted, rejected, canceled, expired). */
    public static OrderEvent toEvent(Order order, OrderEventType type, String producer, Instant now) {
        return toEvent(order, type, producer, now, null, null);
    }

    /**
     * An event with the fill that caused it.
     *
     * @param fillQty quantity of this fill (OrderFilled only)
     * @param fillPrice price of this fill (OrderFilled only)
     */
    public static OrderEvent toEvent(
            Order order,
            OrderEventType type,
            String producer,
            Instant now,
            @Nullable BigDecimal fillQty,
            @Nullable BigDecimal fillPrice) {
        BigDecimal filled = order.getFilledQty();
        UUID key = order.getIdempotencyKey();
        return OrderEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType(type.eventName())
                .setOccurredAt(now.truncatedTo(ChronoUnit.MICROS))
                .setProducer(producer)
                .setOrderId(Objects.requireNonNull(order.getId()))
                .setClientOrderId(Objects.requireNonNull(order.getClientOrderId()))
                .setUserId(Objects.requireNonNull(order.getUserId()))
                .setSymbol(Objects.requireNonNull(order.getSymbol()))
                .setSide(Objects.requireNonNull(order.getSide()).name())
                .setType(Objects.requireNonNull(order.getType()).name())
                .setTif(Objects.requireNonNull(order.getTif()).name())
                .setSource(Objects.requireNonNull(order.getSource()).name())
                .setStatus(Objects.requireNonNull(order.getStatus()).name())
                .setQty(storage(order.getQty()))
                .setNotional(storage(order.getNotional()))
                .setLimitPrice(storage(order.getLimitPrice()))
                .setAlpacaOrderId(order.getAlpacaOrderId())
                .setFilledQty(Objects.requireNonNull(storage(filled == null ? BigDecimal.ZERO : filled)))
                .setAvgFillPrice(storage(order.getAvgFillPrice()))
                .setFillQty(storage(fillQty))
                .setFillPrice(storage(fillPrice))
                .setRejectReason(type == OrderEventType.REJECTED ? order.getRejectReason() : null)
                .setIdempotencyKey(key == null ? null : key.toString())
                .build();
    }

    /** Avro decimal(38,18) needs exactly scale 18; order amounts never have more decimals (validated). */
    private static @Nullable BigDecimal storage(@Nullable BigDecimal value) {
        return value == null ? null : value.setScale(Decimals.STORAGE_SCALE);
    }
}
