package com.cryptotrading.strategy.scheduler;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Metrics of the instance runners (P7-T05); the dashboards come with P7-T11. */
@Component
public class RuntimeMetrics {

    private final AtomicInteger runners = new AtomicInteger();
    private final AtomicInteger members = new AtomicInteger();
    private final Counter catchUpBars;
    private final Counter failures;
    private final Counter takenOver;

    public RuntimeMetrics(MeterRegistry registry) {
        Gauge.builder("strategy_runners_active", runners, AtomicInteger::get)
                .description("Strategy instances running on this service instance")
                .register(registry);
        Gauge.builder("strategy_members", members, AtomicInteger::get)
                .description("Strategy service instances with a live lease, as this one sees them")
                .register(registry);
        catchUpBars = Counter.builder("strategy_catchup_bars")
                .description("Bars read from market-data's history after a start or takeover")
                .register(registry);
        failures = Counter.builder("strategy_runner_failures")
                .description("Runners that stopped on an error (started again at the next rebalance)")
                .register(registry);
        takenOver = Counter.builder("strategy_runner_fenced")
                .description("Runners that stopped because another service instance claimed their snapshot")
                .register(registry);
    }

    void runners(int count) {
        runners.set(count);
    }

    void members(int count) {
        members.set(count);
    }

    void catchUpBars(int count) {
        catchUpBars.increment(count);
    }

    void failed() {
        failures.increment();
    }

    void fenced() {
        takenOver.increment();
    }
}
