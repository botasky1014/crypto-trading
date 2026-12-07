package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.mybatis.fill.ActorProvider;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStateMachine;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.cryptotrading.order.statemachine.Transition;
import com.cryptotrading.order.statemachine.TransitionGuard;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** One guarded UPDATE per transition; runs in the caller's transaction, if any. */
@Service
class OrderStatusServiceImpl implements OrderStatusService {

    private final OrderMapper mapper;
    private final ActorProvider actor;
    private final Clock clock;

    OrderStatusServiceImpl(OrderMapper mapper, ActorProvider actor, ObjectProvider<Clock> clock) {
        this.mapper = mapper;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public boolean apply(Order order, OrderEvent event, StatusChange change) {
        long id = Objects.requireNonNull(order.getId(), "order id");
        long version = Objects.requireNonNull(order.getVersion(), "order version");
        OrderStatus from = Objects.requireNonNull(order.getStatus(), "order status");
        Transition transition = OrderStateMachine.transition(from, event);
        BigDecimal filledQty = change.filledQty();
        if (transition.guard() == TransitionGuard.FILL_PROGRESS && filledQty == null) {
            throw new IllegalArgumentException(event + " in " + from + " needs the cumulative filled quantity");
        }
        Instant now = clock.instant();
        String updatedBy = actor.currentActor();
        int updated = mapper.transition(
                id,
                version,
                from,
                transition.to(),
                transition.to().rank(),
                transition.guard(),
                filledQty,
                change.avgFillPrice(),
                change.alpacaOrderId(),
                change.rejectReason(),
                now,
                updatedBy);
        if (updated == 0) {
            return false;
        }
        order.setStatus(transition.to());
        order.setVersion(version + 1);
        order.setUpdatedAt(now);
        order.setUpdatedBy(updatedBy);
        if (filledQty != null) {
            BigDecimal stored = order.getFilledQty();
            order.setFilledQty(stored == null || filledQty.compareTo(stored) > 0 ? filledQty : stored);
        }
        if (change.avgFillPrice() != null) {
            order.setAvgFillPrice(change.avgFillPrice());
        }
        if (change.alpacaOrderId() != null) {
            order.setAlpacaOrderId(change.alpacaOrderId());
        }
        if (change.rejectReason() != null) {
            order.setRejectReason(change.rejectReason());
        }
        return true;
    }

    @Override
    public boolean raiseFilledQty(Order order, BigDecimal cumulativeQty, @Nullable BigDecimal avgFillPrice) {
        long id = Objects.requireNonNull(order.getId(), "order id");
        Instant now = clock.instant();
        String updatedBy = actor.currentActor();
        if (mapper.raiseFilledQty(id, cumulativeQty, avgFillPrice, now, updatedBy) == 0) {
            return false;
        }
        order.setFilledQty(cumulativeQty);
        if (avgFillPrice != null) {
            order.setAvgFillPrice(avgFillPrice);
        }
        order.setVersion(Objects.requireNonNull(order.getVersion(), "order version") + 1);
        order.setUpdatedAt(now);
        order.setUpdatedBy(updatedBy);
        return true;
    }
}
