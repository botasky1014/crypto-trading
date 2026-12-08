package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.order.converter.OrderConverter;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.util.Objects;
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

    /** A guarded update lost to a concurrent change (e.g. a partial fill) is retried with the fresh row. */
    private static final int ATTEMPTS = 3;

    private static final Logger log = LoggerFactory.getLogger(CancelServiceImpl.class);

    private final OrderMapper orders;
    private final OrderStatusService status;
    private final AlpacaTradingApi alpaca;
    private final AlpacaRateLimiter rateLimiter;
    private final OrderMetrics metrics;

    CancelServiceImpl(
            OrderMapper orders,
            OrderStatusService status,
            AlpacaTradingApi alpaca,
            AlpacaRateLimiter rateLimiter,
            OrderMetrics metrics) {
        this.orders = orders;
        this.status = status;
        this.alpaca = alpaca;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
    }

    @Override
    public OrderResponse cancel(String userId, long orderId) {
        Order order = own(userId, orderId);
        if (order.getStatus() == OrderStatus.CANCEL_REQUESTED) {
            return OrderConverter.toResponse(order);
        }
        requireCancelable(order);
        RateLimitDecision token = order.getSource() == OrderSource.RESET
                ? rateLimiter.tryAcquire(RateLimitPriority.ORDER)
                : rateLimiter.tryAcquireUserOrder(userId);
        if (!token.allowed()) {
            metrics.cancel("no_token");
            throw new BusinessException(
                    CommonErrorCode.TOO_MANY_REQUESTS,
                    "Too many order requests; retry in " + token.retryAfter().toSeconds() + " s");
        }
        for (int attempt = 1; ; attempt++) {
            // AUDIT: ORDER_CANCEL
            if (status.apply(order, OrderEvent.REQUEST_CANCEL, StatusChange.none())) {
                break;
            }
            order = own(userId, orderId);
            if (order.getStatus() == OrderStatus.CANCEL_REQUESTED) {
                return OrderConverter.toResponse(order);
            }
            requireCancelable(order);
            if (attempt == ATTEMPTS) {
                throw new BusinessException(OrderErrorCode.ORDER_NOT_CANCELABLE, "Order " + orderId + " is changing");
            }
        }
        log.info("Order {} of user {} cancel requested", orderId, userId);
        send(order, "requested");
        Order current = orders.selectById(orderId);
        return OrderConverter.toResponse(current == null ? order : current);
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

    private Order own(String userId, long orderId) {
        Order order = orders.selectById(orderId);
        if (order == null || !userId.equals(order.getUserId())) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND, "Order " + orderId + " not found");
        }
        return order;
    }

    /** Only ACCEPTED and PARTIALLY_FILLED have the REQUEST_CANCEL transition (design.md 5.3.1). */
    private static void requireCancelable(Order order) {
        OrderStatus current = Objects.requireNonNull(order.getStatus());
        if (current != OrderStatus.ACCEPTED && current != OrderStatus.PARTIALLY_FILLED) {
            throw new BusinessException(
                    OrderErrorCode.ORDER_NOT_CANCELABLE, "Order " + order.getId() + " is " + current);
        }
    }
}
