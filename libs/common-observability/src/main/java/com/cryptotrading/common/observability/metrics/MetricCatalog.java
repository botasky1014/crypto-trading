package com.cryptotrading.common.observability.metrics;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The metrics of design.md 9.3 as Prometheus sees them: name, type, labels and the services that export them. The
 * names of the service metrics are the constants of the facades ({@link TradeMetrics}, {@link LedgerMetrics},
 * {@link MarketMetrics}, {@link AuditMetrics}, {@link AccountMetrics}, {@link StrategyMetrics}); the outbox, leader and
 * Alpaca metrics are reported by common-kafka, common-leader and the Alpaca starter. {@code MetricCatalogTest} checks
 * the facades against this list; {@code metricsCheck} scrapes the running services.
 */
public final class MetricCatalog {

    /** Prometheus metric types (the {@code # TYPE} line). */
    public enum Type {
        COUNTER,
        GAUGE,
        HISTOGRAM;

        public String prometheus() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One metric of design.md 9.3.
     *
     * @param name Prometheus name ({@code _total} for counters, base unit suffix for timers)
     * @param labels its labels besides {@link #COMMON_TAGS}
     * @param exactLabels false for framework metrics, which add labels of their own ({@code error}, {@code outcome})
     * @param applications the services that export it
     */
    public record Metric(String name, Type type, Set<String> labels, boolean exactLabels, Set<String> applications) {

        public Metric {
            labels = Set.copyOf(labels);
            applications = Set.copyOf(applications);
        }
    }

    /** Tags every service adds to every metric (ObservabilityDefaults); not part of {@link Metric#labels()}. */
    public static final Set<String> COMMON_TAGS = Set.of("application", "instance");

    /** Label names that mean a per-user or per-order value (design.md 9.3: no high-cardinality labels). */
    public static final Set<String> FORBIDDEN_LABELS = Set.of(
            "user",
            "user_id",
            "userid",
            "sub",
            "username",
            "order",
            "order_id",
            "orderid",
            "client_order_id",
            "alpaca_order_id",
            "execution_id",
            "idempotency_key",
            "signal_id",
            "trace_id",
            "span_id",
            "session",
            "session_id",
            "ticket");

    /** Label values that look like an id: containing a UUID or 32 hex digits (trace id), or a number of 6+ digits. */
    public static final Pattern ID_LIKE_VALUE =
            Pattern.compile(".*[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}.*"
                    + "|.*\\b[0-9a-f]{32}\\b.*|\\d{6,}");

    private static final Set<String> ORDER = Set.of("order");
    private static final Set<String> LEDGER = Set.of("ledger");
    private static final Set<String> MARKET_DATA = Set.of("market-data");
    private static final Set<String> LEADERS = Set.of("market-data", "order");
    private static final Set<String> OUTBOX =
            Set.of("account", "audit-service", "ledger", "market-data", "order", "strategy");
    private static final Set<String> TRADE_LABELS = Set.of("symbol", "side", "type", "source");

    /** design.md 9.3, in its order. */
    public static final List<Metric> DESIGN = List.of(
            new Metric(
                    "http_server_requests_seconds",
                    Type.HISTOGRAM,
                    Set.of("uri", "method", "status"),
                    false,
                    Set.of("gateway", "account", "ledger", "market-data", "order", "strategy", "audit-service")),
            // Spring gRPC's observation: name and labels differ from the table's first draft (P5-T01).
            new Metric(
                    "grpc_server_seconds",
                    Type.HISTOGRAM,
                    Set.of("rpc_service", "rpc_method", "grpc_status_code"),
                    false,
                    Set.of("risk")),
            new Metric(name(TradeMetrics.ORDERS, Type.COUNTER), Type.COUNTER, TRADE_LABELS, true, ORDER),
            new Metric(name(TradeMetrics.FILLS, Type.COUNTER), Type.COUNTER, TRADE_LABELS, true, ORDER),
            new Metric(name(TradeMetrics.VOLUME_USD, Type.COUNTER), Type.COUNTER, TRADE_LABELS, true, ORDER),
            new Metric(name(TradeMetrics.ORDER_REJECTED, Type.COUNTER), Type.COUNTER, Set.of("reason"), true, ORDER),
            new Metric(timer(TradeMetrics.SUBMIT_LATENCY), Type.HISTOGRAM, Set.of("type"), true, ORDER),
            new Metric(name(TradeMetrics.UNKNOWN_CURRENT, Type.GAUGE), Type.GAUGE, Set.of(), true, ORDER),
            new Metric(name(TradeMetrics.STATUS_CURRENT, Type.GAUGE), Type.GAUGE, Set.of("status"), true, ORDER),
            new Metric(name(TradeMetrics.CANCEL, Type.COUNTER), Type.COUNTER, Set.of("result"), true, ORDER),
            new Metric(name(TradeMetrics.RECOVERY, Type.COUNTER), Type.COUNTER, Set.of("job", "result"), true, ORDER),
            new Metric(
                    name(TradeMetrics.TRADE_UPDATES, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("event", "outcome"),
                    true,
                    ORDER),
            // Alpaca starter (AlpacaMetrics).
            new Metric(
                    "alpaca_ratelimit_rejected_total",
                    Type.COUNTER,
                    Set.of("bucket", "priority"),
                    true,
                    Set.of("market-data", "order", "ledger")),
            new Metric(
                    "alpaca_http_requests_seconds",
                    Type.HISTOGRAM,
                    Set.of("endpoint", "status"),
                    false,
                    Set.of("market-data", "order", "ledger")),
            new Metric(name(LedgerMetrics.FUNDS_AVAILABLE, Type.GAUGE), Type.GAUGE, Set.of("asset"), true, LEDGER),
            new Metric(name(LedgerMetrics.FUNDS_ALLOCATED, Type.GAUGE), Type.GAUGE, Set.of("asset"), true, LEDGER),
            new Metric(name(LedgerMetrics.OPENINGS_LEFT, Type.GAUGE), Type.GAUGE, Set.of(), true, LEDGER),
            new Metric(name(LedgerMetrics.RECONCILE_DIFF_CURRENT, Type.GAUGE), Type.GAUGE, Set.of(), true, LEDGER),
            new Metric(name(LedgerMetrics.RECONCILE_RUNS, Type.COUNTER), Type.COUNTER, Set.of("result"), true, LEDGER),
            new Metric(
                    name(LedgerMetrics.INVARIANT_VIOLATIONS, Type.GAUGE),
                    Type.GAUGE,
                    Set.of("invariant"),
                    true,
                    LEDGER),
            new Metric(
                    name(LedgerMetrics.INVARIANT_CHECKS, Type.COUNTER), Type.COUNTER, Set.of("result"), true, LEDGER),
            new Metric(
                    name(AccountMetrics.PROVISION, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("result"),
                    true,
                    Set.of("account")),
            new Metric(
                    name(AccountMetrics.USERS_REGISTERED, Type.GAUGE), Type.GAUGE, Set.of(), true, Set.of("account")),
            // common-kafka (OutboxMetrics).
            new Metric("outbox_sent_total", Type.COUNTER, Set.of("topic", "table"), true, OUTBOX),
            new Metric("outbox_send_failed_total", Type.COUNTER, Set.of("topic", "table"), true, OUTBOX),
            new Metric("outbox_pending_current", Type.GAUGE, Set.of("table"), true, OUTBOX),
            new Metric("outbox_stuck_current", Type.GAUGE, Set.of("table"), true, OUTBOX),
            new Metric("outbox_oldest_pending_seconds", Type.GAUGE, Set.of("table"), true, OUTBOX),
            new Metric(
                    timer(MarketMetrics.E2E_LATENCY), Type.HISTOGRAM, Set.of("symbol", "channel"), true, MARKET_DATA),
            // Alpaca starter (AlpacaStream): market-data's market data stream and order's trade updates stream.
            new Metric("md_ws_reconnect_total", Type.COUNTER, Set.of("stream", "reason"), true, LEADERS),
            new Metric(
                    name(MarketMetrics.MESSAGES, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("symbol", "type"),
                    true,
                    MARKET_DATA),
            new Metric(
                    name(MarketMetrics.BACKFILL_BARS, Type.COUNTER), Type.COUNTER, Set.of("symbol"), true, MARKET_DATA),
            new Metric(
                    name(MarketMetrics.ORDERBOOK_CHECK_FAILED, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("symbol"),
                    true,
                    MARKET_DATA),
            new Metric(
                    name(MarketMetrics.ORDERBOOK_REBUILD, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("symbol", "reason"),
                    true,
                    MARKET_DATA),
            // common-leader (LeaderMetrics).
            new Metric("leader_change_total", Type.COUNTER, Set.of("role"), true, LEADERS),
            new Metric("leader_active", Type.GAUGE, Set.of("role"), true, LEADERS),
            new Metric("leader_epoch", Type.GAUGE, Set.of("role"), true, LEADERS),
            // The table's label "instance" is the common tag.
            new Metric(name(MarketMetrics.PUSH_CONNECTIONS, Type.GAUGE), Type.GAUGE, Set.of(), true, MARKET_DATA),
            new Metric(name(MarketMetrics.PUSH_USERS, Type.GAUGE), Type.GAUGE, Set.of(), true, MARKET_DATA),
            new Metric(name(MarketMetrics.PUSH_OFFERED, Type.COUNTER), Type.COUNTER, Set.of("kind"), true, MARKET_DATA),
            new Metric(name(MarketMetrics.PUSH_SENT, Type.COUNTER), Type.COUNTER, Set.of("kind"), true, MARKET_DATA),
            new Metric(
                    name(StrategyMetrics.SIGNALS, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("strategy_type", "action"),
                    true,
                    Set.of("strategy")),
            new Metric(
                    name(AuditMetrics.EVENTS, Type.COUNTER),
                    Type.COUNTER,
                    Set.of("service", "action", "result"),
                    true,
                    Set.of("audit-service")),
            new Metric(
                    name(AuditMetrics.CHAIN_BROKEN, Type.GAUGE),
                    Type.GAUGE,
                    Set.of("partition"),
                    true,
                    Set.of("audit-service")));

    private MetricCatalog() {}

    /** The Prometheus name of a Micrometer meter name: dots to underscores, {@code _total} for counters. */
    public static String name(String meterName, Type type) {
        String name = meterName.replace('.', '_');
        return type == Type.COUNTER ? name + "_total" : name;
    }

    /** The Prometheus name of a Micrometer timer: base unit seconds. */
    public static String timer(String meterName) {
        return meterName.replace('.', '_') + "_seconds";
    }
}
