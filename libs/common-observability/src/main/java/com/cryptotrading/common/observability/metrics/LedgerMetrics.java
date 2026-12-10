package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ledger and platform funds metrics of design.md 9.3, reported by ledger. The gauges hold what the last refresh read
 * from the database (every instance reports the same values: dashboards and alerts take {@code max}).
 */
public final class LedgerMetrics {

    public static final String FUNDS_AVAILABLE = "platform.funds.available";
    public static final String FUNDS_ALLOCATED = "platform.funds.allocated";
    public static final String OPENINGS_LEFT = "platform.openings.left";
    public static final String RECONCILE_DIFF_CURRENT = "ledger.reconcile.diff.current";
    public static final String RECONCILE_RUNS = "ledger.reconcile.runs";
    public static final String INVARIANT_VIOLATIONS = "ledger.invariant.violations";
    public static final String INVARIANT_CHECKS = "ledger.invariant.checks";

    /** Results of {@code ledger_reconcile_runs_total} (P4-T08). */
    public static final List<String> RECONCILE_RESULTS = List.of("ok", "diff", "failed");

    /** Results of {@code ledger_invariant_checks_total} (P4-T08). */
    public static final List<String> INVARIANT_CHECK_RESULTS = List.of("ok", "violated", "failed");

    /** The ledger invariants 1-3 of design.md 5.4. */
    public static final int INVARIANTS = 3;

    private final MeterRegistry registry;
    private final Map<String, AtomicReference<BigDecimal>> available = new ConcurrentHashMap<>();
    private final Map<String, AtomicReference<BigDecimal>> allocated = new ConcurrentHashMap<>();
    private final AtomicLong openDiffs = new AtomicLong();
    private final AtomicLong openingsLeft = new AtomicLong();
    private final AtomicLong[] violations = new AtomicLong[INVARIANTS];
    private final Map<String, Counter> reconcileRuns = new ConcurrentHashMap<>();
    private final Map<String, Counter> invariantChecks = new ConcurrentHashMap<>();

    public LedgerMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder(RECONCILE_DIFF_CURRENT, openDiffs, AtomicLong::get)
                .description("Reconciliation differences waiting for an admin")
                .register(registry);
        Gauge.builder(OPENINGS_LEFT, openingsLeft, AtomicLong::get)
                .description("New accounts PLATFORM's available USD can still fund")
                .register(registry);
        for (int i = 0; i < INVARIANTS; i++) {
            violations[i] = new AtomicLong();
            Gauge.builder(INVARIANT_VIOLATIONS, violations[i], AtomicLong::get)
                    .description("Rows violating a ledger invariant at the last check")
                    .tag("invariant", Integer.toString(i + 1))
                    .register(registry);
        }
        for (String result : RECONCILE_RESULTS) {
            reconcileRuns.put(
                    result,
                    Counter.builder(RECONCILE_RUNS)
                            .description("Platform reconciliation runs by result")
                            .tag("result", result)
                            .register(registry));
        }
        for (String result : INVARIANT_CHECK_RESULTS) {
            invariantChecks.put(
                    result,
                    Counter.builder(INVARIANT_CHECKS)
                            .description("Checks of the ledger invariants 1-3 by result")
                            .tag("result", result)
                            .register(registry));
        }
    }

    /** {@code platform_funds_available{asset}} and {@code platform_funds_allocated{asset}} (P4-T10). */
    public void platformFunds(String asset, BigDecimal platformAvailable, BigDecimal allocatedToUsers) {
        available
                .computeIfAbsent(
                        asset,
                        name -> gauge(FUNDS_AVAILABLE, "PLATFORM's available balance (not allocated to users)", name))
                .set(platformAvailable);
        allocated
                .computeIfAbsent(
                        asset,
                        name -> gauge(
                                FUNDS_ALLOCATED,
                                "What the users hold in total (available + frozen of every account but PLATFORM)",
                                name))
                .set(allocatedToUsers);
    }

    /** {@code platform_openings_left}. */
    public void openingsLeft(long count) {
        openingsLeft.set(count);
    }

    /** {@code ledger_reconcile_diff_current}: OPEN reconciliation differences. */
    public void openReconcileDiffs(long count) {
        openDiffs.set(count);
    }

    /** {@code ledger_reconcile_runs_total{result}}, one of {@link #RECONCILE_RESULTS}. */
    public void reconcileRun(String result) {
        counter(reconcileRuns, RECONCILE_RUNS, result).increment();
    }

    /** {@code ledger_invariant_violations{invariant}}: rows violating invariant 1-3 at the last check. */
    public void invariantViolations(int invariant, long rows) {
        violations[invariant - 1].set(rows);
    }

    /** {@code ledger_invariant_checks_total{result}}, one of {@link #INVARIANT_CHECK_RESULTS}. */
    public void invariantCheck(String result) {
        counter(invariantChecks, INVARIANT_CHECKS, result).increment();
    }

    private Counter counter(Map<String, Counter> counters, String name, String result) {
        Counter counter = counters.get(result);
        if (counter == null) {
            throw new IllegalArgumentException("Unknown result of " + name + ": " + result);
        }
        return counter;
    }

    private AtomicReference<BigDecimal> gauge(String name, String description, String asset) {
        AtomicReference<BigDecimal> value = new AtomicReference<>(BigDecimal.ZERO);
        Gauge.builder(name, value, v -> v.get().doubleValue())
                .description(description)
                .tag("asset", asset)
                .register(registry);
        return value;
    }
}
