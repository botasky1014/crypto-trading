package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.events.Topics;
import com.cryptotrading.order.converter.OrderEventConverter;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderEventType;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Writes {@code order.events} messages to the outbox (key = userId), in the caller's transaction, after the status
 * change they describe.
 */
@Component
class OrderEventPublisher {

    private final EventOutbox events;
    private final Clock clock;
    private final String producer;

    OrderEventPublisher(EventOutbox events, Environment environment, ObjectProvider<Clock> clock) {
        this.events = events;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.producer = environment.getProperty("spring.application.name", "order");
    }

    /** An event without a fill (accepted, rejected, canceled, expired). */
    void publish(Order order, OrderEventType type) {
        publish(order, type, null, null);
    }

    /** OrderFilled with this execution's quantity and price; the order's status and cumulative fill as they are now. */
    void publishFill(Order order, BigDecimal fillQty, BigDecimal fillPrice) {
        publish(order, OrderEventType.FILLED, fillQty, fillPrice);
    }

    private void publish(
            Order order, OrderEventType type, @Nullable BigDecimal fillQty, @Nullable BigDecimal fillPrice) {
        events.publish(
                Topics.ORDER_EVENTS,
                Objects.requireNonNull(order.getUserId()),
                OrderEventConverter.toEvent(order, type, producer, clock.instant(), fillQty, fillPrice));
    }
}
