package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Trading metrics of design.md 9.3, reported by order. Labels never carry a user or order id.
 *
 * <p>Series with a known, small set of label values (cancel and recovery results) are registered at 0 when the
 * facade is created, so they exist before the first event. The per-order series ({@link OrderLabels}) are
 * registered at 0 with {@link #register(OrderLabels)} for the label sets order has seen before: a counter that
 * first appears with value 1 loses that increment in {@code increase()}.
 */
public final class TradeMetrics {

    public static final String ORDERS = "trade.orders";
    public static final String FILLS = "trade.fills";
    public static final String VOLUME_USD = "trade.volume.usd";
    public static final String ORDER_REJECTED = "trade.order.rejected";
    public static final String SUBMIT_LATENCY = "order.submit.latency";
    public static final String UNKNOWN_CURRENT = "order.unknown.current";
    public static final String STATUS_CURRENT = "order.status.current";
    public static final String CANCEL = "order.cancel";
    public static final String RECOVERY = "order.recovery";
    public static final String TRADE_UPDATES = "order.trade.updates";

    public static final String JOB_UNKNOWN = "unknown";
    public static final String JOB_POLL = "poll";
    public static final String JOB_STUCK_NEW = "stuck_new";

    /** Results of {@code order_cancel_total} (P5-T08). */
    public static final List<String> CANCEL_RESULTS = List.of(
            "requested",
            "resent",
            "deferred_to_poll",
            "not_cancelable_at_alpaca",
            "alpaca_failed",
            "no_token",
            "resend_no_token");

    /**
     * Results of {@code order_recovery_total} that do not depend on a trade update outcome, by job (P5-T07). The
     * outcome-based ones ({@code found_applied}, {@code stale}, ...) appear when they first happen.
     */
    public static final Map<String, List<String>> RECOVERY_RESULTS = recoveryResults();

    /** The labels of the per-order counters: symbol, side, type, source. */
    public record OrderLabels(String symbol, String side, String type, String source) {}

    private final MeterRegistry registry;
    private final AtomicLong unknownOrders = new AtomicLong();
    private final Map<String, AtomicLong> ordersByStatus = new LinkedHashMap<>();

    /** @param statuses every order status; each gets an {@code order_status_current} series. */
    public TradeMetrics(MeterRegistry registry, Collection<String> statuses) {
        this.registry = registry;
        Gauge.builder(UNKNOWN_CURRENT, unknownOrders, AtomicLong::get)
                .description("Orders in UNKNOWN (refreshed from the database)")
                .register(registry);
        for (String status : statuses) {
            AtomicLong count = new AtomicLong();
            ordersByStatus.put(status, count);
            Gauge.builder(STATUS_CURRENT, count, AtomicLong::get)
                    .description("Orders per status (refreshed from the database)")
                    .tag("status", status)
                    .register(registry);
        }
        CANCEL_RESULTS.forEach(this::cancelCounter);
        RECOVERY_RESULTS.forEach((job, results) -> results.forEach(result -> recoveryCounter(job, result)));
    }

    /**
     * {@code order_unknown_current} and {@code order_status_current{status}} (P5-T11): the counts read last; a status
     * missing from {@code counts} is 0.
     */
    public void orderStatuses(Map<String, Long> counts, String unknownStatus) {
        ordersByStatus.forEach((status, gauge) -> gauge.set(counts.getOrDefault(status, 0L)));
        unknownOrders.set(counts.getOrDefault(unknownStatus, 0L));
    }

    /**
     * Registers {@code trade_orders_total}, {@code trade_fills_total} and (pairs quoted in USD)
     * {@code trade_volume_usd_total} of the labels at 0, so their first increment shows in {@code increase()}.
     */
    public void register(OrderLabels order) {
        ordersCounter(order);
        fillsCounter(order);
        if (quotedInUsd(order)) {
            volumeCounter(order);
        }
    }

    /** {@code trade_orders_total}: an order was received (created), whatever happens to it next. */
    public void orderPlaced(OrderLabels order) {
        ordersCounter(order).increment();
    }

    /**
     * {@code trade_fills_total} and {@code trade_volume_usd_total} (P5-T11): a new execution. Volume is
     * {@code qty x price} for pairs quoted in USD; other quotes are not converted. Call it once the execution is
     * committed.
     */
    public void fill(OrderLabels order, BigDecimal qty, BigDecimal price) {
        fillsCounter(order).increment();
        if (quotedInUsd(order)) {
            volumeCounter(order).increment(qty.multiply(price).doubleValue());
        }
    }

    /** {@code trade_order_rejected_total}: rejected locally (REJECTED_LOCAL reason) or by Alpaca (ALPACA_*). */
    public void orderRejected(String reason) {
        Counter.builder(ORDER_REJECTED)
                .description("Rejected orders, by reason code")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /** {@code order_submit_latency_seconds}: from SUBMITTING until Alpaca accepted the order. */
    public void submitted(String type, Duration latency) {
        Timer.builder(SUBMIT_LATENCY)
                .description("Time from SUBMITTING to ACCEPTED (the Alpaca call)")
                .tag("type", type)
                .publishPercentileHistogram()
                .register(registry)
                .record(latency);
    }

    /** {@code order_cancel_total}: cancel requests to Alpaca by result ({@link #CANCEL_RESULTS}). */
    public void cancel(String result) {
        cancelCounter(result).increment();
    }

    /** {@code order_recovery_total}: what the recovery jobs did, by job and result. */
    public void recovery(String job, String result) {
        recoveryCounter(job, result).increment();
    }

    /** {@code order_trade_updates_total}: trade updates by Alpaca event type and what they did locally. */
    public void tradeUpdate(String event, String outcome) {
        Counter.builder(TRADE_UPDATES)
                .description("Trade updates received by the leader, by event and outcome")
                .tag("event", event)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    private Counter ordersCounter(OrderLabels order) {
        return Counter.builder(ORDERS)
                .description("Orders received")
                .tags(tags(order))
                .register(registry);
    }

    private Counter fillsCounter(OrderLabels order) {
        return Counter.builder(FILLS)
                .description("Executions (fills) recorded")
                .tags(tags(order))
                .register(registry);
    }

    private Counter volumeCounter(OrderLabels order) {
        return Counter.builder(VOLUME_USD)
                .description("Traded value in USD (qty x price of every execution)")
                .tags(tags(order))
                .register(registry);
    }

    private static boolean quotedInUsd(OrderLabels order) {
        return order.symbol().endsWith("/USD");
    }

    private Counter cancelCounter(String result) {
        return Counter.builder(CANCEL)
                .description("Order cancels, by result")
                .tag("result", result)
                .register(registry);
    }

    private Counter recoveryCounter(String job, String result) {
        return Counter.builder(RECOVERY)
                .description("Orders handled by the recovery jobs, by job and result")
                .tag("job", job)
                .tag("result", result)
                .register(registry);
    }

    private static String[] tags(OrderLabels order) {
        return new String[] {
            "symbol", order.symbol(), "side", order.side(), "type", order.type(), "source", order.source()
        };
    }

    private static Map<String, List<String>> recoveryResults() {
        Map<String, List<String>> results = new LinkedHashMap<>();
        results.put(JOB_UNKNOWN, List.of("resubmitted", "not_resubmitted", "query_failed", "failed", "no_token"));
        results.put(
                JOB_POLL,
                List.of("not_found", "cancel_resent", "cancel_not_resent", "query_failed", "failed", "no_token"));
        results.put(JOB_STUCK_NEW, List.of("rejected", "release_failed", "failed", "no_token"));
        return Map.copyOf(results);
    }
}
