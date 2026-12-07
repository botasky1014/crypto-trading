package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.events.Topics;
import com.cryptotrading.order.converter.OrderEventConverter;
import com.cryptotrading.order.mapper.SubmitOutboxMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderEventType;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The local transactions of the submission (design.md 5.3.2): each status change together with its event (outbox,
 * {@code order.events}) and the state of the submit message. The Alpaca call happens between them.
 */
@Component
class SubmitRecords {

    private final SubmitOutboxMapper submitOutbox;
    private final OrderStatusService status;
    private final EventOutbox events;
    private final Clock clock;
    private final String producer;

    SubmitRecords(
            SubmitOutboxMapper submitOutbox,
            OrderStatusService status,
            EventOutbox events,
            Environment environment,
            ObjectProvider<Clock> clock) {
        this.submitOutbox = submitOutbox;
        this.status = status;
        this.events = events;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.producer = environment.getProperty("spring.application.name", "order");
    }

    /** Claims due messages for this instance (see {@link SubmitOutboxMapper#claimDue}). */
    @Transactional
    public List<Long> claimDue(int limit, long leaseMillis) {
        return submitOutbox.claimDue(limit, leaseMillis);
    }

    /** FUNDS_FROZEN to SUBMITTING, counting the attempt; false when the order was changed meanwhile. */
    @Transactional
    public boolean markSubmitting(Order order) {
        if (!status.apply(order, OrderEvent.SUBMIT, StatusChange.none())) {
            return false;
        }
        submitOutbox.countAttempt(id(order));
        return true;
    }

    /** Alpaca accepted the order: ACCEPTED (from SUBMITTING or UNKNOWN), OrderAccepted, message done. */
    @Transactional
    public boolean accept(Order order, String alpacaOrderId) {
        boolean moved = status.apply(order, OrderEvent.ACCEPT, StatusChange.accepted(alpacaOrderId));
        if (moved) {
            publish(order, OrderEventType.ACCEPTED);
        }
        submitOutbox.markSent(id(order), moved ? null : "accepted by Alpaca, order was changed meanwhile");
        return moved;
    }

    /** Alpaca refused the order: REJECTED with the reason, OrderRejected (ledger releases the freeze). */
    @Transactional
    public boolean reject(Order order, String reason, @Nullable String message) {
        boolean moved = status.apply(order, OrderEvent.REJECT, StatusChange.rejected(reason));
        if (moved) {
            publish(order, OrderEventType.REJECTED);
        }
        submitOutbox.markSent(id(order), message);
        return moved;
    }

    /**
     * The outcome is unknown (timeout, connection error, 429 or open circuit after the order went SUBMITTING):
     * UNKNOWN, never resubmitted from here; the recovery job asks Alpaca by client_order_id (design.md 5.3.4).
     */
    @Transactional
    public boolean uncertain(Order order, String error) {
        boolean moved = status.apply(order, OrderEvent.SUBMIT_UNCERTAIN, StatusChange.none());
        submitOutbox.markSent(id(order), error);
        return moved;
    }

    /** No submission needed any more (e.g. the order is no longer FUNDS_FROZEN). */
    @Transactional
    public void finish(long orderId, String note) {
        submitOutbox.markSent(orderId, note);
    }

    /** Not now (no Alpaca token): due again after the delay, nothing else changes. */
    @Transactional
    public void postpone(long orderId, long delayMillis, String reason) {
        submitOutbox.postpone(orderId, delayMillis, reason);
    }

    private void publish(Order order, OrderEventType type) {
        events.publish(
                Topics.ORDER_EVENTS,
                Objects.requireNonNull(order.getUserId()),
                OrderEventConverter.toEvent(order, type, producer, clock.instant()));
    }

    private static long id(Order order) {
        return Objects.requireNonNull(order.getId());
    }
}
