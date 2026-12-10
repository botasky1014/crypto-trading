package com.cryptotrading.common.observability.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.common.observability.metrics.MetricCatalog.Metric;
import com.cryptotrading.common.observability.metrics.PrometheusText.Family;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/**
 * The facades export the metrics of design.md 9.3 with the names, types and labels of {@link MetricCatalog}, without
 * per-user or per-order labels; series with a fixed set of label values exist before the first event (P8-T04).
 */
class MetricCatalogTest {

    /** Catalog metrics the facades of this module report (the rest come from other libraries or Spring). */
    static final Set<String> FACADE_OWNED = Set.of(
            "trade_orders_total",
            "trade_fills_total",
            "trade_volume_usd_total",
            "trade_order_rejected_total",
            "order_submit_latency_seconds",
            "order_unknown_current",
            "order_status_current",
            "order_cancel_total",
            "order_recovery_total",
            "order_trade_updates_total",
            "platform_funds_available",
            "platform_funds_allocated",
            "platform_openings_left",
            "ledger_reconcile_diff_current",
            "ledger_reconcile_runs_total",
            "ledger_invariant_violations",
            "ledger_invariant_checks_total",
            "account_provision_total",
            "account_users_registered",
            "md_e2e_latency_seconds",
            "md_messages_total",
            "md_backfill_bars_total",
            "md_orderbook_check_failed_total",
            "md_orderbook_rebuild_total",
            "push_ws_connections_current",
            "push_ws_users_current",
            "md_push_offered_total",
            "md_push_sent_total",
            "strategy_signals_total",
            "audit_events_total",
            "audit_chain_broken");

    @Test
    void facadesExportTheCatalog() {
        PrometheusMeterRegistry registry = registry();
        TradeMetrics trade = new TradeMetrics(registry, List.of("NEW", "UNKNOWN", "FILLED"));
        LedgerMetrics ledger = new LedgerMetrics(registry);
        MarketMetrics market = new MarketMetrics(registry);
        AuditMetrics audit = new AuditMetrics(registry, 6);
        new AccountMetrics(registry);
        StrategyMetrics strategy = new StrategyMetrics(registry);

        // The series that only appear with an event.
        TradeMetrics.OrderLabels order = new TradeMetrics.OrderLabels("BTC/USD", "BUY", "MARKET", "MANUAL");
        trade.orderPlaced(order);
        trade.fill(order, new BigDecimal("0.001"), new BigDecimal("45000"));
        trade.orderRejected("R04");
        trade.submitted("MARKET", Duration.ofMillis(40));
        trade.tradeUpdate("fill", "applied");
        ledger.platformFunds("USD", new BigDecimal("1000"), new BigDecimal("500"));
        market.message("trade", "BTC/USD");
        market.e2eLatency("BTC/USD", "ticker", Duration.ofMillis(120));
        market.trackSymbol("BTC/USD");
        market.orderBookRebuilt("BTC/USD", "snapshot");
        market.pushConnections(new ConcurrentHashMap<>(), Map::size);
        market.pushUsers(new ConcurrentHashMap<>(), Map::size);
        strategy.signal("MA_CROSS", "BUY");
        audit.recorded("order", "ORDER_CREATE", "SUCCESS");

        Map<String, Family> families = PrometheusText.parse(registry.scrape());
        List<String> problems = new ArrayList<>();
        for (Metric metric : MetricCatalog.DESIGN) {
            if (!FACADE_OWNED.contains(metric.name())) {
                continue;
            }
            Family family = families.get(metric.name());
            if (family == null) {
                problems.add(metric.name() + ": not exported");
                continue;
            }
            problems.addAll(MetricRules.violations(metric, family));
        }
        families.values().forEach(family -> problems.addAll(MetricRules.highCardinality(family)));
        assertThat(problems).isEmpty();
    }

    @Test
    void rareSeriesExistBeforeTheirFirstEvent() {
        PrometheusMeterRegistry registry = registry();
        new TradeMetrics(registry, List.of("NEW"));
        new LedgerMetrics(registry);
        new AccountMetrics(registry);
        new MarketMetrics(registry).trackSymbol("BTC/USD");

        Map<String, Family> families = PrometheusText.parse(registry.scrape());

        assertThat(families)
                .containsKeys(
                        "order_cancel_total",
                        "order_recovery_total",
                        "ledger_reconcile_runs_total",
                        "ledger_invariant_checks_total",
                        "ledger_invariant_violations",
                        "account_provision_total",
                        "md_orderbook_check_failed_total",
                        "md_backfill_bars_total",
                        "md_e2e_latency_seconds");
        assertThat(families.get("order_cancel_total").samples()).hasSize(TradeMetrics.CANCEL_RESULTS.size());
    }

    @Test
    void volumeIsOnlyCountedForUsdPairs() {
        PrometheusMeterRegistry registry = registry();
        TradeMetrics trade = new TradeMetrics(registry, List.of());

        trade.fill(new TradeMetrics.OrderLabels("ETH/BTC", "BUY", "LIMIT", "MANUAL"), BigDecimal.ONE, BigDecimal.TEN);

        assertThat(registry.find(TradeMetrics.FILLS).counter()).isNotNull();
        assertThat(registry.find(TradeMetrics.VOLUME_USD).counter()).isNull();
    }

    @Test
    void catalogUsesNoHighCardinalityLabels() {
        for (Metric metric : MetricCatalog.DESIGN) {
            assertThat(metric.labels()).doesNotContainAnyElementsOf(MetricCatalog.FORBIDDEN_LABELS);
            assertThat(metric.applications()).isNotEmpty();
        }
        assertThat(MetricCatalog.DESIGN.stream().map(Metric::name)).doesNotHaveDuplicates();
    }

    @Test
    void idLikeValuesAreFlagged() {
        Family family = PrometheusText.parse("""
                        # TYPE x_total counter
                        x_total{application="order",symbol="BTC/USD",who="3f1c2a77-8e1b-4a7e-9c5b-0d2f4e6a8b10"} 1.0
                        x_total{application="order",symbol="BTC/USD",order_id="12"} 1.0
                        x_total{application="order",symbol="BTC/USD",status="200",partition="3"} 1.0
                        """).get("x_total");

        assertThat(MetricRules.highCardinality(family))
                .containsExactly(
                        "x_total: label who has an id-like value 3f1c2a77-8e1b-4a7e-9c5b-0d2f4e6a8b10",
                        "x_total: label order_id");
    }

    private static PrometheusMeterRegistry registry() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.config().commonTags("application", "test", "instance", "localhost:8080");
        return registry;
    }
}
