package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.observability.metrics.TradeMetrics;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * order's side of the trading metrics: turns orders into the labels of the {@link TradeMetrics} facade (P8-T04),
 * which defines the names and labels of design.md 9.3, and counts fills once their transaction commits.
 */
@Component
class OrderMetrics {

    private final TradeMetrics metrics;

    OrderMetrics(MeterRegistry registry) {
        this.metrics = new TradeMetrics(
                registry,
                Arrays.stream(OrderStatus.values()).map(OrderStatus::name).toList());
    }

    /**
     * {@code order_unknown_current} and {@code order_status_current{status}} (P5-T11): every instance reports the
     * counts it read last; a status without orders is 0.
     */
    void orderStatuses(Map<OrderStatus, Long> counts) {
        Map<String, Long> byName = new HashMap<>();
        counts.forEach((status, count) -> byName.put(status.name(), count));
        metrics.orderStatuses(byName, OrderStatus.UNKNOWN.name());
    }

    /**
     * {@code trade_fills_total} and {@code trade_volume_usd_total} (P5-T11): a new execution was recorded. Counted
     * once the transaction commits, so a rolled back fill is not counted.
     */
    void fill(Order order, BigDecimal qty, BigDecimal price) {
        TradeMetrics.OrderLabels labels = labels(order);
        Runnable count = () -> metrics.fill(labels, qty, price);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    count.run();
                }
            });
        } else {
            count.run();
        }
    }

    /** {@code order_cancel_total}: cancel requests to Alpaca by result (P5-T08). */
    void cancel(String result) {
        metrics.cancel(result);
    }

    /** {@code order_recovery_total}: what the recovery jobs did, by job and result. */
    void recovery(String job, String result) {
        metrics.recovery(job, result);
    }

    /**
     * Registers the per-order series ({@code trade_orders_total}, {@code trade_fills_total},
     * {@code trade_volume_usd_total}) of the order's labels at 0 ({@link OrderSeriesRegistration}).
     */
    void register(Order order) {
        metrics.register(labels(order));
    }

    /** {@code trade_orders_total}: an order was received (created), whatever happens to it next. */
    void orderPlaced(Order order) {
        metrics.orderPlaced(labels(order));
    }

    /** {@code trade_order_rejected_total}: rejected locally (REJECTED_LOCAL) or by Alpaca (REJECTED). */
    void orderRejected(String reason) {
        metrics.orderRejected(reason);
    }

    /** {@code order_submit_latency_seconds}: from SUBMITTING until Alpaca accepted the order. */
    void submitted(Order order, Duration latency) {
        metrics.submitted(Objects.requireNonNull(order.getType()).name(), latency);
    }

    /** {@code order_trade_updates_total}: trade updates by Alpaca event type and what they did locally. */
    void tradeUpdate(String event, TradeUpdateOutcome outcome) {
        metrics.tradeUpdate(event, outcome.name().toLowerCase(Locale.ROOT));
    }

    private static TradeMetrics.OrderLabels labels(Order order) {
        return new TradeMetrics.OrderLabels(
                Objects.requireNonNull(order.getSymbol()),
                Objects.requireNonNull(order.getSide()).name(),
                Objects.requireNonNull(order.getType()).name(),
                Objects.requireNonNull(order.getSource()).name());
    }
}
