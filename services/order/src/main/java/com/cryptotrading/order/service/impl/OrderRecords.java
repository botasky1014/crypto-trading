package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.mybatis.fill.ActorProvider;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderIdempotencyMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.mapper.SubmitOutboxMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStatus;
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

    /** Strategy and reset orders are placed for their user (design.md 5.9.2 onBehalfOf); manual ones by the user. */
    static final String ON_BEHALF_OF_OWNER = "#order.source.name() == 'MANUAL' ? null : #order.userId";

    /** Error code of a guarded change that found the order already moved on (nothing written). */
    static final String ORDER_CHANGED = "ORDER_CHANGED";

    private final OrderMapper orders;
    private final OrderIdempotencyMapper idempotency;
    private final SubmitOutboxMapper submitOutbox;
    private final OrderStatusService status;
    private final ActorProvider actor;
    private final Clock clock;
    private final TraceContinuation traces;

    OrderRecords(
            OrderMapper orders,
            OrderIdempotencyMapper idempotency,
            SubmitOutboxMapper submitOutbox,
            OrderStatusService status,
            ActorProvider actor,
            ObjectProvider<Clock> clock,
            TraceContinuation traces) {
        this.orders = orders;
        this.idempotency = idempotency;
        this.submitOutbox = submitOutbox;
        this.status = status;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.traces = traces;
    }

    /**
     * Inserts the NEW order together with the user's Idempotency-Key. When the key exists (also when a concurrent
     * request with the same key committed first), nothing is kept.
     *
     * @return false when the key was used before: the order was rolled back
     */
    @Transactional
    public boolean insertNew(Order order, UUID key) {
        order.setIdempotencyKey(key);
        order.setTraceParent(traces.currentTraceParent());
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
    @Transactional
    @Audited(
            action = "ORDER_CREATE",
            resourceType = OrderSnapshots.ORDER,
            resourceId = "#order.id",
            onBehalfOf = ON_BEHALF_OF_OWNER,
            failedWhen = "!#result",
            errorCode = "'" + ORDER_CHANGED + "'")
    public boolean markFrozen(Order order) {
        if (!status.apply(order, OrderEvent.FREEZE_FUNDS, StatusChange.none())) {
            return false;
        }
        submitOutbox.insert(Objects.requireNonNull(order.getId()));
        return true;
    }

    /**
     * Placement ends in REJECTED_LOCAL (trading guard, R08, risk, freeze refused): stored and recorded as a failed
     * ORDER_CREATE with the reason as error code (P6-T04).
     *
     * @return false when the order was no longer NEW
     */
    @Transactional
    @Audited(
            action = "ORDER_CREATE",
            resourceType = OrderSnapshots.ORDER,
            resourceId = "#order.id",
            onBehalfOf = ON_BEHALF_OF_OWNER,
            failedWhen = "true",
            errorCode = "#reason")
    public boolean rejectNew(Order order, String reason) {
        return rejectLocally(order, reason);
    }

    /**
     * Recovery of an order stuck NEW (P5-T07): its freeze was released, now REJECTED_LOCAL; recorded as
     * ORDER_RECOVER.
     *
     * @return false when the order was no longer NEW
     */
    @Transactional
    @Audited(
            action = "ORDER_RECOVER",
            resourceType = OrderSnapshots.ORDER,
            resourceId = "#order.id",
            reason = "'stuck NEW, rejected with ' + #reason",
            failedWhen = "!#result",
            errorCode = "'" + ORDER_CHANGED + "'")
    public boolean rejectStuck(Order order, String reason) {
        return rejectLocally(order, reason);
    }

    /**
     * ACCEPTED / PARTIALLY_FILLED to CANCEL_REQUESTED under the row lock (design.md 5.3.6), recorded as ORDER_CANCEL:
     * also when the order is not the user's (404) or cannot be canceled (409). An order already CANCEL_REQUESTED is
     * returned as it is ({@code requested} false).
     */
    @Transactional
    @Audited(action = "ORDER_CANCEL", resourceType = OrderSnapshots.ORDER, resourceId = "#orderId")
    public CancelRequest requestCancel(String userId, long orderId) {
        Order order = orders.selectForUpdate(orderId);
        if (order == null || !userId.equals(order.getUserId())) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND, "Order " + orderId + " not found");
        }
        OrderStatus current = Objects.requireNonNull(order.getStatus());
        if (current == OrderStatus.CANCEL_REQUESTED) {
            return new CancelRequest(order, false);
        }
        if (current != OrderStatus.ACCEPTED && current != OrderStatus.PARTIALLY_FILLED) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_CANCELABLE, "Order " + orderId + " is " + current);
        }
        if (!status.apply(order, OrderEvent.REQUEST_CANCEL, StatusChange.none())) {
            // The row is locked: a guarded update cannot lose here.
            throw new IllegalStateException("Order " + orderId + " changed under its row lock");
        }
        return new CancelRequest(order, true);
    }

    /** The order after {@link #requestCancel}; {@code requested} false when it was CANCEL_REQUESTED already. */
    record CancelRequest(Order order, boolean requested) {}

    /** NEW to REJECTED_LOCAL with the reason; false when the order was no longer NEW. */
    private boolean rejectLocally(Order order, String reason) {
        return status.apply(order, OrderEvent.REJECT_LOCALLY, StatusChange.rejected(reason));
    }
}
