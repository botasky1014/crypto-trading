package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Trading metrics of design.md 9.3. */
@Component
class OrderMetrics {

    private final MeterRegistry registry;
    private final AtomicLong unknownOrders = new AtomicLong();

    OrderMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("order.unknown.current", unknownOrders, AtomicLong::get)
                .description("Orders in UNKNOWN (refreshed from the database)")
                .register(registry);
    }

    /** {@code order_unknown_current}: every instance reports the count it read last. */
    void unknownOrders(long count) {
        unknownOrders.set(count);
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
