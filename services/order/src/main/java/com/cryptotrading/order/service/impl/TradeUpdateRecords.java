package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.order.mapper.OrderFillMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.entity.OrderFill;
import com.cryptotrading.order.model.enums.OrderEventType;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStateMachine;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The local transaction of one trade update (design.md 5.3.5, P5-T06): the order row is locked, the status moves
 * forward through the state machine, a fill is stored once per Alpaca execution id, and the events go to the
 * outbox in the same transaction. Repeated and out-of-order updates change nothing they should not: the status only
 * moves forward, the cumulative fill only grows, and every execution is recorded (and announced) exactly once.
 */
@Component
class TradeUpdateRecords {

    /** reject_reason of an order Alpaca rejected on the trade updates stream (no HTTP status there). */
    static final String STREAM_REJECT_REASON = "ALPACA_REJECTED";

    private static final Logger log = LoggerFactory.getLogger(TradeUpdateRecords.class);

    private final OrderMapper orders;
    private final OrderFillMapper fills;
    private final OrderStatusService status;
    private final OrderEventPublisher events;
    private final OrderMetrics metrics;
    private final Clock clock;

    TradeUpdateRecords(
            OrderMapper orders,
            OrderFillMapper fills,
            OrderStatusService status,
            OrderEventPublisher events,
            OrderMetrics metrics,
            ObjectProvider<Clock> clock) {
        this.orders = orders;
        this.fills = fills;
        this.status = status;
        this.events = events;
        this.metrics = metrics;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * Applies {@code event} (mapped from the update's type) to order {@code orderId}.
     *
     * @param update its {@code order} is not null
     */
    @Transactional
    public TradeUpdateOutcome apply(long orderId, OrderEvent event, TradeUpdate update) {
        Order order = orders.selectForUpdate(orderId);
        if (order == null) {
            log.warn("Trade update {} for unknown order {}", update.eventName(), orderId);
            return TradeUpdateOutcome.UNKNOWN_ORDER;
        }
        var reported = Objects.requireNonNull(update.order(), "the order of the trade update");
        String alpacaOrderId = reported.id().toString();
        boolean changed = false;
        // A fill or cancel reported before the submit response was handled (or after a lost `new`): Alpaca has
        // the order, so it is accepted first (SUBMITTING / UNKNOWN -> ACCEPTED).
        if (event != OrderEvent.ACCEPT && event != OrderEvent.REJECT) {
            changed = accept(order, alpacaOrderId);
        }
        changed |= switch (event) {
            case ACCEPT -> accept(order, alpacaOrderId);
            case REJECT -> reject(order, alpacaOrderId);
            case PARTIAL_FILL, FILL ->
                fill(order, event, update, alpacaOrderId, reported.filledQty(), reported.filledAvgPrice());
            case CANCEL, EXPIRE -> finish(order, event, alpacaOrderId, reported.filledQty(), reported.filledAvgPrice());
            default -> throw new IllegalArgumentException("Not a trade update event: " + event);
        };
        return changed ? TradeUpdateOutcome.APPLIED : TradeUpdateOutcome.STALE;
    }

    private boolean accept(Order order, String alpacaOrderId) {
        if (!OrderStateMachine.isAllowed(status(order), OrderEvent.ACCEPT)
                || !status.apply(order, OrderEvent.ACCEPT, StatusChange.accepted(alpacaOrderId))) {
            return false;
        }
        events.publish(order, OrderEventType.ACCEPTED);
        return true;
    }

    private boolean reject(Order order, String alpacaOrderId) {
        if (!OrderStateMachine.isAllowed(status(order), OrderEvent.REJECT)) {
            if (status(order) == OrderStatus.UNKNOWN) {
                // UNKNOWN has no REJECT edge: the recovery job (P5-T07) asks Alpaca and finishes the order.
                log.warn("Order {} is UNKNOWN; leaving Alpaca's rejection to the recovery job", order.getId());
            }
            return false;
        }
        StatusChange change = new StatusChange(null, null, alpacaOrderId, STREAM_REJECT_REASON);
        if (!status.apply(order, OrderEvent.REJECT, change)) {
            return false;
        }
        events.publish(order, OrderEventType.REJECTED);
        metrics.orderRejected(STREAM_REJECT_REASON);
        return true;
    }

    /**
     * A {@code partial_fill} or {@code fill}: the execution is stored and announced (OrderFilled) once; the status
     * moves when the table allows it, otherwise only the cumulative fill grows (e.g. a partial fill after a cancel
     * request, design.md 5.3.1). A partial fill that arrives after the order is FILLED changes neither, but its
     * execution is still new: ledger books it (and releases the rest of the freeze once all fills are in, P5-T05).
     */
    private boolean fill(
            Order order,
            OrderEvent event,
            TradeUpdate update,
            String alpacaOrderId,
            @Nullable BigDecimal cumulativeQty,
            @Nullable BigDecimal avgPrice) {
        String executionId = update.executionId();
        BigDecimal qty = update.qty();
        BigDecimal price = update.price();
        if (executionId == null || qty == null || price == null || cumulativeQty == null) {
            log.error(
                    "Trade update {} of order {} without execution id, quantity, price or cumulative quantity: {}",
                    update.eventName(),
                    order.getId(),
                    update.raw());
            return false;
        }
        boolean moved = false;
        if (OrderStateMachine.isAllowed(status(order), event)) {
            moved = status.apply(order, event, new StatusChange(cumulativeQty, avgPrice, alpacaOrderId, null));
        }
        if (!moved) {
            moved = status.raiseFilledQty(order, cumulativeQty, avgPrice);
        }
        boolean newExecution = fills.insertIfAbsent(fill(order, executionId, qty, price, update.timestamp())) == 1;
        if (newExecution) {
            events.publishFill(order, qty, price);
        }
        return moved || newExecution;
    }

    /** {@code canceled} / {@code expired}: final, with the cumulative fill Alpaca reports (maybe ahead of the fills). */
    private boolean finish(
            Order order,
            OrderEvent event,
            String alpacaOrderId,
            @Nullable BigDecimal cumulativeQty,
            @Nullable BigDecimal avgPrice) {
        if (OrderStateMachine.isAllowed(status(order), event)
                && status.apply(order, event, new StatusChange(cumulativeQty, avgPrice, alpacaOrderId, null))) {
            events.publish(order, event == OrderEvent.CANCEL ? OrderEventType.CANCELED : OrderEventType.EXPIRED);
            return true;
        }
        return false;
    }

    private OrderFill fill(
            Order order, String executionId, BigDecimal qty, BigDecimal price, @Nullable Instant timestamp) {
        OrderFill fill = new OrderFill();
        fill.setOrderId(order.getId());
        fill.setExecutionId(executionId);
        fill.setQty(qty);
        fill.setPrice(price);
        fill.setFilledAt(timestamp == null ? clock.instant() : timestamp);
        return fill;
    }

    private static OrderStatus status(Order order) {
        return Objects.requireNonNull(order.getStatus(), "order status");
    }
}
