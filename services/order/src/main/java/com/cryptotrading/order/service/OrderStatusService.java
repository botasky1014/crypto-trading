package com.cryptotrading.order.service;

import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.statemachine.OrderEvent;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Changes an order's status through the state machine (design.md 5.3.1). */
public interface OrderStatusService {

    /**
     * Applies {@code event} to the order as read (its status and version) with the transition's guarded update.
     * On success the entity is updated to the new status and version.
     *
     * @return {@code true} when the order changed; {@code false} when the stored order was changed concurrently or
     *     is already further along (a stale or repeated report): the caller re-reads the order if it still cares
     * @throws com.cryptotrading.order.statemachine.IllegalTransitionException when the event is not allowed in the
     *     order's status
     */
    boolean apply(Order order, OrderEvent event, StatusChange change);

    /**
     * Raises the stored cumulative fill (and its average price) without changing the status, for fills reported
     * where the state machine has no fill transition (design.md 5.3.1: a partial fill after a cancel request). The
     * stored value never decreases.
     *
     * @return {@code true} when the stored fill was smaller and is now {@code cumulativeQty}
     */
    boolean raiseFilledQty(Order order, BigDecimal cumulativeQty, @Nullable BigDecimal avgFillPrice);
}
