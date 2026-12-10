package com.cryptotrading.common.observability.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Strategy metrics, reported by strategy: {@code strategy_signals_total{strategy_type,action}} of design.md 9.3 and
 * the runner metrics of P7-T05 (the Trading dashboard shows the running instances per service instance, P7-T11).
 */
public final class StrategyMetrics {

    public static final String SIGNALS = "strategy.signals";
    public static final String RUNNERS_ACTIVE = "strategy.runners.active";
    public static final String MEMBERS = "strategy.members";
    public static final String CATCHUP_BARS = "strategy.catchup.bars";
    public static final String RUNNER_FAILURES = "strategy.runner.failures";
    public static final String RUNNER_FENCED = "strategy.runner.fenced";

    private final MeterRegistry registry;
    private final AtomicInteger runners = new AtomicInteger();
    private final AtomicInteger members = new AtomicInteger();
    private final Counter catchUpBars;
    private final Counter failures;
    private final Counter fenced;

    public StrategyMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder(RUNNERS_ACTIVE, runners, AtomicInteger::get)
                .description("Strategy instances running on this service instance")
                .register(registry);
        Gauge.builder(MEMBERS, members, AtomicInteger::get)
                .description("Strategy service instances with a live lease, as this one sees them")
                .register(registry);
        catchUpBars = Counter.builder(CATCHUP_BARS)
                .description("Bars read from market-data's history after a start or takeover")
                .register(registry);
        failures = Counter.builder(RUNNER_FAILURES)
                .description("Runners that stopped on an error (started again at the next rebalance)")
                .register(registry);
        fenced = Counter.builder(RUNNER_FENCED)
                .description("Runners that stopped because another service instance claimed their snapshot")
                .register(registry);
    }

    /** {@code strategy_signals_total{strategy_type,action}}: a new signal was stored. */
    public void signal(String strategyType, String action) {
        Counter.builder(SIGNALS)
                .description("Signals of the strategy instances")
                .tag("strategy_type", strategyType)
                .tag("action", action)
                .register(registry)
                .increment();
    }

    public void runners(int count) {
        runners.set(count);
    }

    public void members(int count) {
        members.set(count);
    }

    public void catchUpBars(int count) {
        catchUpBars.increment(count);
    }

    public void runnerFailed() {
        failures.increment();
    }

    public void runnerFenced() {
        fenced.increment();
    }
}
