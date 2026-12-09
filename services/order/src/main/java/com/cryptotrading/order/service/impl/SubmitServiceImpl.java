package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.SubmitService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The submit half of the order Saga (design.md 5.3.2): token (user bucket, then global bucket, design.md 5.6), then
 * SUBMITTING, then {@code POST /v2/orders} with the order's client_order_id. Accepted → ACCEPTED, refused (4xx) →
 * REJECTED, anything else → UNKNOWN, which only the recovery job resolves (never a second POST from here, design.md
 * 5.3.4). Without a token the message waits and is not dropped.
 */
@Service
class SubmitServiceImpl implements SubmitService {

    private static final Logger log = LoggerFactory.getLogger(SubmitServiceImpl.class);

    static final String SPAN_SUBMIT = "order submit";
    static final String SPAN_RESUBMIT = "order resubmit";

    private final SubmitRecords records;
    private final OrderMapper orders;
    private final AlpacaTradingApi alpaca;
    private final AlpacaRateLimiter rateLimiter;
    private final OrderProperties properties;
    private final OrderMetrics metrics;
    private final TraceContinuation traces;

    SubmitServiceImpl(
            SubmitRecords records,
            OrderMapper orders,
            AlpacaTradingApi alpaca,
            AlpacaRateLimiter rateLimiter,
            OrderProperties properties,
            OrderMetrics metrics,
            TraceContinuation traces) {
        this.traces = traces;
        this.records = records;
        this.orders = orders;
        this.alpaca = alpaca;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public int dispatchDue() {
        OrderProperties.Submit settings = properties.getSubmit();
        List<Long> due =
                records.claimDue(settings.getBatchSize(), settings.getLease().toMillis());
        for (long orderId : due) {
            try {
                submit(orderId);
            } catch (RuntimeException e) {
                // Stays claimed until the lease ends, then it is tried again.
                log.error("Submitting order {} failed", orderId, e);
            }
        }
        return due.size();
    }

    private void submit(long orderId) {
        Order order = orders.selectById(orderId);
        if (order == null) {
            records.finish(orderId, "order not found");
            return;
        }
        // Continues the trace of the placing request (P8-T02): risk, freeze, POST to Alpaca in one trace.
        traces.inSpan(SPAN_SUBMIT, order.getTraceParent(), () -> LogFields.withOrderId(orderId, () -> submit(order)));
    }

    private void submit(Order order) {
        long orderId = Objects.requireNonNull(order.getId());
        OrderStatus status = Objects.requireNonNull(order.getStatus());
        if (status == OrderStatus.SUBMITTING) {
            // An earlier attempt went SUBMITTING and its instance died (or lost the lease) before the outcome was
            // written: Alpaca may have the order, so the recovery job decides, not a second POST.
            records.uncertain(order, "SUBMITTING when the message was claimed again");
            return;
        }
        if (status != OrderStatus.FUNDS_FROZEN) {
            records.finish(orderId, "order is " + status);
            return;
        }
        RateLimitDecision token = order.getSource() == OrderSource.RESET
                ? rateLimiter.tryAcquire(RateLimitPriority.ORDER)
                : rateLimiter.tryAcquireUserOrder(Objects.requireNonNull(order.getUserId()));
        if (!token.allowed()) {
            Duration wait = token.retryAfter().compareTo(properties.getSubmit().getMinRetryDelay()) < 0
                    ? properties.getSubmit().getMinRetryDelay()
                    : token.retryAfter();
            records.postpone(orderId, wait.toMillis(), "no Alpaca token (" + token.rejectedBy() + ")");
            return;
        }
        if (!records.markSubmitting(order)) {
            log.info("Order {} changed before it was submitted, skipping", orderId);
            return;
        }
        post(order, false);
    }

    @Override
    public boolean resubmit(long orderId) {
        Order order = orders.selectById(orderId);
        if (order == null || order.getStatus() != OrderStatus.UNKNOWN) {
            return false;
        }
        return traces.inSpan(
                SPAN_RESUBMIT, order.getTraceParent(), () -> LogFields.withOrderId(orderId, () -> resubmit(order)));
    }

    private boolean resubmit(Order order) {
        long orderId = Objects.requireNonNull(order.getId());
        // The user's token was spent on the first attempt: the resubmission takes a global ORDER token only.
        RateLimitDecision token = rateLimiter.tryAcquire(RateLimitPriority.ORDER);
        if (!token.allowed()) {
            log.info("No Alpaca token to resubmit order {} ({}); next round", orderId, token.rejectedBy());
            return false;
        }
        if (!records.markResubmitting(order)) {
            log.info("Order {} is no longer UNKNOWN, not resubmitted", orderId);
            return false;
        }
        log.info("Resubmitting order {} with client_order_id {}", orderId, order.getClientOrderId());
        post(order, true);
        return true;
    }

    /** POST /v2/orders for a SUBMITTING order and records the outcome. */
    private void post(Order order, boolean resubmission) {
        long orderId = Objects.requireNonNull(order.getId());
        PlaceOrderRequest request = request(order);
        long started = System.nanoTime();
        com.cryptotrading.alpaca.model.trading.Order placed;
        try {
            placed = alpaca.placeOrder(request);
        } catch (AlpacaRejectedException e) {
            if (resubmission && isDuplicateClientOrderId(e)) {
                // Alpaca has the order after all (it arrived after the 404): the next recovery round finds it.
                log.warn("Resubmitted order {} already exists at Alpaca; back to UNKNOWN", orderId);
                records.uncertain(order, "duplicate client_order_id on resubmission");
                return;
            }
            String reason = "ALPACA_" + e.httpStatus();
            log.warn("Alpaca rejected order {}: {} {}", orderId, e.httpStatus(), e.alpacaMessage());
            if (records.reject(order, reason, e.alpacaMessage())) {
                metrics.orderRejected(reason);
            }
            return;
        } catch (AlpacaException e) {
            log.warn("Outcome of order {} unknown: {}", orderId, e.toString());
            records.uncertain(order, e.getClass().getSimpleName() + ": " + e.getMessage());
            return;
        }
        // Alpaca accepted the order: the call counts, whoever writes ACCEPTED. The leader often does first (the
        // trade update pending_new / new arrives before the response), so this is not tied to records.accept (P5-T11).
        metrics.submitted(order, Duration.ofNanos(System.nanoTime() - started));
        String alpacaOrderId = placed.id().toString();
        log.info("Order {} accepted by Alpaca as {} ({})", orderId, alpacaOrderId, placed.status());
        if (records.accept(order, alpacaOrderId)) {
            return;
        }
        // Changed while the call ran, e.g. taken for UNKNOWN by another instance: accept it from there.
        Order current = orders.selectById(orderId);
        if (current != null && current.getStatus() == OrderStatus.UNKNOWN) {
            records.accept(current, alpacaOrderId);
        }
    }

    /** Alpaca's answer to a second order with the same client_order_id (422). */
    static boolean isDuplicateClientOrderId(AlpacaRejectedException e) {
        String message = e.alpacaMessage();
        return e.httpStatus() == 422 && message != null && message.contains("client_order_id");
    }

    static PlaceOrderRequest request(Order order) {
        Symbol symbol = Symbol.parse(Objects.requireNonNull(order.getSymbol()));
        com.cryptotrading.alpaca.model.trading.OrderSide side = order.getSide() == OrderSide.BUY
                ? com.cryptotrading.alpaca.model.trading.OrderSide.BUY
                : com.cryptotrading.alpaca.model.trading.OrderSide.SELL;
        com.cryptotrading.alpaca.model.trading.TimeInForce tif = order.getTif() == TimeInForce.IOC
                ? com.cryptotrading.alpaca.model.trading.TimeInForce.IOC
                : com.cryptotrading.alpaca.model.trading.TimeInForce.GTC;
        String clientOrderId = Objects.requireNonNull(order.getClientOrderId());
        BigDecimal qty = order.getQty();
        if (order.getType() == OrderType.LIMIT) {
            return PlaceOrderRequest.limit(
                    symbol,
                    side,
                    plain(Objects.requireNonNull(qty)),
                    plain(Objects.requireNonNull(order.getLimitPrice())),
                    tif,
                    clientOrderId);
        }
        if (qty != null) {
            return PlaceOrderRequest.marketQty(symbol, side, plain(qty), tif, clientOrderId);
        }
        return PlaceOrderRequest.marketNotional(
                symbol, side, plain(Objects.requireNonNull(order.getNotional())), tif, clientOrderId);
    }

    /** Stored amounts have scale 18; Alpaca gets them without trailing zeros. */
    private static BigDecimal plain(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
