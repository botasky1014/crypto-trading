package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;

/**
 * Market data metrics of design.md 9.3, reported by market-data (plus two operational counters of its own). The
 * WebSocket reconnects of the Alpaca streams ({@code md_ws_reconnect_total}) are counted by the Alpaca starter.
 */
public final class MarketMetrics {

    public static final String MESSAGES = "md.messages";
    public static final String E2E_LATENCY = "md.e2e.latency";
    public static final String BACKFILL_BARS = "md.backfill.bars";
    public static final String ORDERBOOK_CHECK_FAILED = "md.orderbook.check.failed";
    public static final String ORDERBOOK_REBUILD = "md.orderbook.rebuild";
    public static final String PUSH_CONNECTIONS = "push.ws.connections.current";
    /** Distinct users with a browser connection on this instance; summed over instances = online users (P8-T06). */
    public static final String PUSH_USERS = "push.ws.users.current";
    /**
     * Market messages offered to browser connections / sent to them, per kind: the coalescing ratio of the push
     * (design.md 9.1 Market Data, P8-T06). Trades are sent in batches, ticker, bars and order books as the latest value.
     */
    public static final String PUSH_OFFERED = "md.push.offered";

    public static final String PUSH_SENT = "md.push.sent";
    /** Kinds of {@link #PUSH_OFFERED} / {@link #PUSH_SENT}. */
    public static final List<String> PUSH_KINDS = List.of("ticker", "bars", "book", "trades");
    /** Not in design.md 9.3: events that could not be sent to Kafka or Redis, by topic. */
    public static final String PUBLISH_FAILED = "md.publish.failed";
    /** Not in design.md 9.3: order book updates older than the book, dropped. */
    public static final String ORDERBOOK_UPDATES_IGNORED = "md.orderbook.updates.ignored";

    private final MeterRegistry registry;
    private final Map<String, Counter> pushCounters = new ConcurrentHashMap<>();

    public MarketMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Channels of {@code md_e2e_latency_seconds}. */
    public static final List<String> E2E_CHANNELS = List.of("ticker", "book");

    /**
     * A symbol market-data now keeps an order book for: its series that only change on rare events or with a browser
     * connected ({@code md_orderbook_check_failed_total}, {@code md_backfill_bars_total},
     * {@code md_e2e_latency_seconds}) exist at 0 from then on.
     */
    public void trackSymbol(String symbol) {
        orderBookCheckFailedCounter(symbol);
        backfillCounter(symbol);
        E2E_CHANNELS.forEach(channel -> e2eTimer(symbol, channel));
    }

    /** {@code md_messages_total{symbol,type}}: a message the leader sent (trade / quote / bar / orderbook). */
    public void message(String type, String symbol) {
        Counter.builder(MESSAGES)
                .description("Market data messages sent by the leader")
                .tag("type", type)
                .tag("symbol", symbol)
                .register(registry)
                .increment();
    }

    /** {@code md_backfill_bars_total{symbol}}: minute bars a new leader backfilled. */
    public void backfillBars(String symbol, int count) {
        backfillCounter(symbol).increment(count);
    }

    /** {@code md_orderbook_check_failed_total{symbol}}: the periodic check found the book too far from Alpaca's. */
    public void orderBookCheckFailed(String symbol) {
        orderBookCheckFailedCounter(symbol).increment();
    }

    /** {@code md_orderbook_rebuild_total{symbol,reason}}: {@code snapshot} (stream) or {@code check} (REST). */
    public void orderBookRebuilt(String symbol, String reason) {
        Counter.builder(ORDERBOOK_REBUILD)
                .description("Order books rebuilt, by reason")
                .tag("symbol", symbol)
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    /** {@code md_orderbook_updates_ignored_total{symbol}}. */
    public void orderBookUpdateIgnored(String symbol) {
        Counter.builder(ORDERBOOK_UPDATES_IGNORED)
                .description("Order book updates older than the book, dropped")
                .tag("symbol", symbol)
                .register(registry)
                .increment();
    }

    /** {@code md_publish_failed_total{topic}} (a Kafka topic, or redis-orderbook). */
    public void publishFailed(String topic) {
        Counter.builder(PUBLISH_FAILED)
                .description("Market data that could not be published, by destination")
                .tag("topic", topic)
                .register(registry)
                .increment();
    }

    /**
     * {@code md_e2e_latency_seconds{symbol,channel}}: Alpaca's time of the data to the push to a browser connection;
     * channel {@code ticker} or {@code book}.
     */
    public void e2eLatency(String symbol, String channel, Duration latency) {
        e2eTimer(symbol, channel).record(latency);
    }

    private Timer e2eTimer(String symbol, String channel) {
        return Timer.builder(E2E_LATENCY)
                .description("Alpaca time of the data to the push to a browser")
                .tag("symbol", symbol)
                .tag("channel", channel)
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(5))
                .maximumExpectedValue(Duration.ofSeconds(30))
                .register(registry);
    }

    /** Registers the push series (at 0) and the users gauge; market-data's push hub calls it once. */
    public <T> void pushUsers(T connections, ToDoubleFunction<T> users) {
        Gauge.builder(PUSH_USERS, connections, users)
                .description("Distinct users with a browser WebSocket connection on this instance")
                .register(registry);
        PUSH_KINDS.forEach(kind -> {
            pushCounter(PUSH_OFFERED, kind);
            pushCounter(PUSH_SENT, kind);
        });
    }

    /** {@code count} connections were offered one market message of {@code kind} (one of {@link #PUSH_KINDS}). */
    public void pushOffered(String kind, int count) {
        if (count > 0) {
            pushCounter(PUSH_OFFERED, kind).increment(count);
        }
    }

    /** One market message of {@code kind} was sent to a connection. */
    public void pushSent(String kind) {
        pushCounter(PUSH_SENT, kind).increment();
    }

    private Counter pushCounter(String name, String kind) {
        return pushCounters.computeIfAbsent(
                name + "/" + kind,
                key -> Counter.builder(name)
                        .description(
                                name.equals(PUSH_OFFERED)
                                        ? "Market messages offered to browser connections"
                                        : "Market messages sent to browser connections")
                        .tag("kind", kind)
                        .register(registry));
    }

    /** {@code push_ws_connections_current}: browser WebSocket connections of this instance. */
    public <T> void pushConnections(T connections, ToDoubleFunction<T> count) {
        Gauge.builder(PUSH_CONNECTIONS, connections, count)
                .description("Browser WebSocket connections of this instance")
                .register(registry);
    }

    private Counter backfillCounter(String symbol) {
        return Counter.builder(BACKFILL_BARS)
                .description("Minute bars backfilled by a new leader")
                .tag("symbol", symbol)
                .register(registry);
    }

    private Counter orderBookCheckFailedCounter(String symbol) {
        return Counter.builder(ORDERBOOK_CHECK_FAILED)
                .description("Order book checks that found the book too far from Alpaca's")
                .tag("symbol", symbol)
                .register(registry);
    }
}
