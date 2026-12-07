package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.mybatis.fill.ActorProvider;
import com.cryptotrading.order.mapper.OrderIdempotencyMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.mapper.SubmitOutboxMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/** The local transactions of order placement (design.md 5.3.2); the remote calls happen between them. */
@Component
class OrderRecords {

    private final OrderMapper orders;
    private final OrderIdempotencyMapper idempotency;
    private final SubmitOutboxMapper submitOutbox;
    private final OrderStatusService status;
    private final ActorProvider actor;
    private final Clock clock;

    OrderRecords(
            OrderMapper orders,
            OrderIdempotencyMapper idempotency,
            SubmitOutboxMapper submitOutbox,
            OrderStatusService status,
            ActorProvider actor,
            ObjectProvider<Clock> clock) {
        this.orders = orders;
        this.idempotency = idempotency;
        this.submitOutbox = submitOutbox;
        this.status = status;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * Inserts the NEW order together with the user's Idempotency-Key. When the key exists (also when a concurrent
     * request with the same key committed first), nothing is kept.
     *
     * @return false when the key was used before: the order was rolled back
     */
    @Transactional
    public boolean insertNew(Order order, UUID key) {
        orders.insert(order);
        String userId = Objects.requireNonNull(order.getUserId());
        int recorded = idempotency.insertIfAbsent(
                userId, key, Objects.requireNonNull(order.getId()), clock.instant(), actor.currentActor());
        if (recorded == 0) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return false;
        }
        return true;
    }

    /**
     * Risk passed and the funds are frozen: FUNDS_FROZEN and the submit message in one transaction.
     *
     * @return false when the order was no longer NEW (nothing written)
     */
    // AUDIT: ORDER_CREATE
    @Transactional
    public boolean markFrozen(Order order) {
        if (!status.apply(order, OrderEvent.FREEZE_FUNDS, StatusChange.none())) {
            return false;
        }
        submitOutbox.insert(Objects.requireNonNull(order.getId()));
        return true;
    }

    /** NEW to REJECTED_LOCAL with the reason; false when the order was no longer NEW. */
    @Transactional
    public boolean rejectLocally(Order order, String reason) {
        return status.apply(order, OrderEvent.REJECT_LOCALLY, StatusChange.rejected(reason));
    }
}
