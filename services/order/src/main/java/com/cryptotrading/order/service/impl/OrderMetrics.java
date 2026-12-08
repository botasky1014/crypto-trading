package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Trading metrics of design.md 9.3. */
@Component
class OrderMetrics {

    private final MeterRegistry registry;
    private final AtomicLong unknownOrders = new AtomicLong();
    private final Map<OrderStatus, AtomicLong> ordersByStatus = new EnumMap<>(OrderStatus.class);

    OrderMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("order.unknown.current", unknownOrders, AtomicLong::get)
                .description("Orders in UNKNOWN (refreshed from the database)")
                .register(registry);
        for (OrderStatus status : OrderStatus.values()) {
            AtomicLong count = new AtomicLong();
            ordersByStatus.put(status, count);
            Gauge.builder("order.status.current", count, AtomicLong::get)
                    .description("Orders per status (refreshed from the database)")
                    .tag("status", status.name())
                    .register(registry);
        }
    }

    /**
     * {@code order_unknown_current} and {@code order_status_current{status}} (P5-T11): every instance reports the
     * counts it read last; a status without orders is 0.
     */
    void orderStatuses(Map<OrderStatus, Long> counts) {
        ordersByStatus.forEach((status, gauge) -> gauge.set(counts.getOrDefault(status, 0L)));
        unknownOrders.set(counts.getOrDefault(OrderStatus.UNKNOWN, 0L));
    }

    /**
     * {@code trade_fills_total} and {@code trade_volume_usd_total} (P5-T11), labels symbol, side, type, source: a
     * new execution was recorded. Counted once the transaction commits, so a rolled back fill is not counted. Volume
     * is {@code qty x price} for pairs quoted in USD (all the platform trades); other quotes are not converted.
     */
    void fill(Order order, BigDecimal qty, BigDecimal price) {
        String symbol = Objects.requireNonNull(order.getSymbol());
        String side = Objects.requireNonNull(order.getSide()).name();
        String type = Objects.requireNonNull(order.getType()).name();
        String source = Objects.requireNonNull(order.getSource()).name();
        Runnable count = () -> {
            Counter.builder("trade.fills")
                    .description("Executions (fills) recorded")
                    .tags("symbol", symbol, "side", side, "type", type, "source", source)
                    .register(registry)
                    .increment();
            if (symbol.endsWith("/USD")) {
                Counter.builder("trade.volume.usd")
                        .description("Traded value in USD (qty x price of every execution)")
                        .tags("symbol", symbol, "side", side, "type", type, "source", source)
                        .register(registry)
                        .increment(qty.multiply(price).doubleValue());
            }
        };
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
        Counter.builder("order.cancel")
                .description("Order cancels, by result")
                .tag("result", result)
                .register(registry)
                .increment();
    }

    /** {@code order_recovery_total}: what the recovery jobs did, by job and result. */
    void recovery(String job, String result) {
        Counter.builder("order.recovery")
                .description("Orders handled by the recovery jobs, by job and result")
                .tag("job", job)
                .tag("result", result)
                .register(registry)
                .increment();
    }

    /** {@code trade_orders_total}: an order was received (created), whatever happens to it next. */
    void orderPlaced(Order order) {
        Counter.builder("trade.orders")
                .description("Orders received")
                .tag("symbol", Objects.requireNonNull(order.getSymbol()))
                .tag("side", Objects.requireNonNull(order.getSide()).name())
                .tag("type", Objects.requireNonNull(order.getType()).name())
                .tag("source", Objects.requireNonNull(order.getSource()).name())
                .register(registry)
                .increment();
    }

    /** {@code trade_order_rejected_total}: rejected locally (REJECTED_LOCAL) or by Alpaca (REJECTED). */
    void orderRejected(String reason) {
        Counter.builder("trade.order.rejected")
                .description("Rejected orders, by reason code")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /** {@code order_submit_latency_seconds}: from SUBMITTING until Alpaca accepted the order. */
    void submitted(Order order, Duration latency) {
        Timer.builder("order.submit.latency")
                .description("Time from SUBMITTING to ACCEPTED (the Alpaca call)")
                .tag("type", Objects.requireNonNull(order.getType()).name())
                .publishPercentileHistogram()
                .register(registry)
                .record(latency);
    }

    /** {@code order_trade_updates_total}: trade updates by Alpaca event type and what they did locally. */
    void tradeUpdate(String event, TradeUpdateOutcome outcome) {
        Counter.builder("order.trade.updates")
                .description("Trade updates received by the leader, by event and outcome")
                .tag("event", event)
                .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .register(registry)
                .increment();
    }
}
