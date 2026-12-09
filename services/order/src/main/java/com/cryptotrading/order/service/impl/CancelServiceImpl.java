package com.cryptotrading.order.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.order.converter.OrderConverter;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * DELETE /api/orders/{id} (design.md 5.3.6). The status changes before the call, so a fill report that arrives
 * meanwhile still wins (CANCEL_REQUESTED → FILLED); a failed call leaves CANCEL_REQUESTED and the open orders poll
 * sends the cancel again while Alpaca shows the order open (decided 2026-12-08, P5-T08). No order event: only what
 * Alpaca reports (OrderCanceled / OrderFilled) is announced.
 */
@Service
class CancelServiceImpl implements CancelService {

    private static final Logger log = LoggerFactory.getLogger(CancelServiceImpl.class);

    /** Only these have the REQUEST_CANCEL transition (design.md 5.3.1). */
    private static final Set<OrderStatus> CANCELABLE = EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED);

    private static final List<OrderStatus> FINAL =
            Arrays.stream(OrderStatus.values()).filter(OrderStatus::isFinal).toList();

    private final OrderMapper orders;
    private final OrderRecords records;
    private final AlpacaTradingApi alpaca;
    private final AlpacaRateLimiter rateLimiter;
    private final OrderMetrics metrics;

    CancelServiceImpl(
            OrderMapper orders,
            OrderRecords records,
            AlpacaTradingApi alpaca,
            AlpacaRateLimiter rateLimiter,
            OrderMetrics metrics) {
        this.orders = orders;
        this.records = records;
        this.alpaca = alpaca;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
    }

    @Override
    public OrderResponse cancel(String userId, long orderId) {
        return LogFields.withOrderId(orderId, () -> cancelOrder(userId, orderId));
    }

    private OrderResponse cancelOrder(String userId, long orderId) {
        Order order = orders.selectById(orderId);
        boolean own = order != null && userId.equals(order.getUserId());
        if (own && order.getStatus() == OrderStatus.CANCEL_REQUESTED) {
            return OrderConverter.toResponse(order);
        }
        boolean tokenTaken = false;
        if (own && CANCELABLE.contains(order.getStatus())) {
            RateLimitDecision token = order.getSource() == OrderSource.RESET
                    ? rateLimiter.tryAcquire(RateLimitPriority.ORDER)
                    : rateLimiter.tryAcquireUserOrder(userId);
            if (!token.allowed()) {
                metrics.cancel("no_token");
                throw new BusinessException(
                        CommonErrorCode.TOO_MANY_REQUESTS,
                        "Too many order requests; retry in "
                                + token.retryAfter().toSeconds() + " s");
            }
            tokenTaken = true;
        }
        // Decided again under the row lock and audited as ORDER_CANCEL (P6-T04): a refusal (404 someone else's or no
        // order, 409 not cancelable) is thrown there, without a token taken for it.
        OrderRecords.CancelRequest request = records.requestCancel(userId, orderId);
        Order requested = request.order();
        if (!request.requested()) {
            return OrderConverter.toResponse(requested);
        }
        log.info("Order {} of user {} cancel requested", orderId, userId);
        if (!tokenTaken) {
            // Became cancelable after the first read (e.g. just accepted): the open orders poll sends the cancel.
            log.info("Order {}: no token taken for the cancel; the open orders poll sends it", orderId);
            metrics.cancel("deferred_to_poll");
            return OrderConverter.toResponse(requested);
        }
        send(requested, "requested");
        Order current = orders.selectById(orderId);
        return OrderConverter.toResponse(current == null ? requested : current);
    }

    @Override
    public OrderResponse cancelIfOpen(String userId, long orderId) {
        Order order = orders.selectById(orderId);
        if (order == null || !userId.equals(order.getUserId())) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND, "Order " + orderId + " not found");
        }
        if (!CANCELABLE.contains(order.getStatus())) {
            return OrderConverter.toResponse(order);
        }
        try {
            return cancel(userId, orderId);
        } catch (BusinessException e) {
            if (e.getErrorCode() != OrderErrorCode.ORDER_NOT_CANCELABLE) {
                throw e;
            }
            // Changed meanwhile (filled, or canceled by someone else).
            Order current = Objects.requireNonNull(orders.selectById(orderId));
            return OrderConverter.toResponse(current);
        }
    }

    @Override
    public CancelAllResponse cancelAll(String userId) {
        int requested = 0;
        for (Order order : open(userId)) {
            if (!CANCELABLE.contains(order.getStatus())) {
                continue;
            }
            long orderId = Objects.requireNonNull(order.getId());
            RateLimitDecision token = rateLimiter.tryAcquire(RateLimitPriority.ORDER);
            OrderRecords.CancelRequest request;
            try {
                request = records.requestCancel(userId, orderId);
            } catch (BusinessException e) {
                // Final or changed meanwhile (e.g. filled): nothing to cancel.
                log.info("Order {} of user {} not canceled: {}", orderId, userId, e.getMessage());
                continue;
            }
            if (!request.requested()) {
                continue;
            }
            requested++;
            if (token.allowed()) {
                send(request.order(), "requested");
            } else {
                log.info("Order {}: no token for the cancel of all orders; the open orders poll sends it", orderId);
                metrics.cancel("deferred_to_poll");
            }
        }
        int stillOpen = open(userId).size();
        log.info("Cancel of all orders of user {}: {} requested, {} not final", userId, requested, stillOpen);
        return new CancelAllResponse(stillOpen, requested);
    }

    private List<Order> open(String userId) {
        return orders.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .notIn(Order::getStatus, FINAL)
                .orderByAsc(Order::getId));
    }

    @Override
    public boolean resend(Order order) {
        RateLimitDecision token = rateLimiter.tryAcquire(RateLimitPriority.ORDER);
        if (!token.allowed()) {
            log.info("No Alpaca token to resend the cancel of order {}; next poll", order.getId());
            metrics.cancel("resend_no_token");
            return false;
        }
        log.info("Resending the cancel of order {} (still open at Alpaca)", order.getId());
        send(order, "resent");
        return true;
    }

    /**
     * DELETE /v2/orders/{id}. A refusal (e.g. 422, already filled) and a failure both leave the order as it is: the
     * trade updates or the poll settle it.
     */
    private void send(Order order, String result) {
        UUID alpacaOrderId = UUID.fromString(Objects.requireNonNull(order.getAlpacaOrderId(), "alpaca order id"));
        try {
            alpaca.cancelOrder(alpacaOrderId);
            metrics.cancel(result);
        } catch (AlpacaRejectedException e) {
            log.info(
                    "Alpaca did not cancel order {}: {} {}; the trade updates decide",
                    order.getId(),
                    e.httpStatus(),
                    e.alpacaMessage());
            metrics.cancel("not_cancelable_at_alpaca");
        } catch (AlpacaException e) {
            log.warn(
                    "Cancel of order {} not sent: {}; the open orders poll sends it again",
                    order.getId(),
                    e.toString());
            metrics.cancel("alpaca_failed");
        }
    }
}
