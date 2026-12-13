package com.cryptotrading.strategy.scheduler;

import com.cryptotrading.common.observability.metrics.StrategyMetrics;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.strategy.client.MarketDataBarsClient;
import com.cryptotrading.strategy.client.MemberLeases;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.client.RuntimeStateStore;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.service.SignalService;
import com.cryptotrading.strategy.service.StrategyRuntimeService;
import com.cryptotrading.strategy.strategy.StrategyLogics;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sharding of running strategy instances over the strategy service instances (design.md 5.7.2, P7-T05). Every
 * {@code strategy.runtime.rebalance-interval} (5 s) each service instance renews its lease, reads the live leases and
 * the RUNNING instances, keeps the ones Rendezvous hashing gives it and starts / stops runners for the difference.
 *
 * <p>While the service instances do not yet agree on the member list (a lease just appeared or expired) an instance
 * can briefly run on two of them; the snapshot's owner field stops the former owner at its next write, and signals are
 * idempotent (P7-T09). An instance that nobody runs for a moment catches up from market-data's bar history.
 */
@Component
@ConditionalOnProperty(name = "strategy.runtime.enabled", havingValue = "true", matchIfMissing = true)
public class ShardScheduler {

    private static final Logger log = LoggerFactory.getLogger(ShardScheduler.class);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(2);

    private final MemberLeases leases;
    private final StrategyRuntimeService runtime;
    private final Runners runners;
    private final StrategyLogics logics;
    private final RuntimeStateStore store;
    private final MarketDataBarsClient history;
    private final SignalService signals;
    private final PairRulesClient pairRules;
    private final StrategyProperties properties;
    private final Clock clock;
    private final StrategyMetrics metrics;
    private final TraceContinuation traces;

    /**
     * Serializes {@link #rebalance()} and {@link #shutdown()}: the shutdown runs on the closing thread while the
     * scheduler still runs, and a rebalance in flight would start the runners it just stopped again (and they would
     * catch up from market-data's history in a closing service instance).
     */
    private final Object lifecycle = new Object();

    /** Set by {@link #shutdown()}, under {@link #lifecycle}: no rebalance after it. */
    private boolean closed;

    public ShardScheduler(
            MemberLeases leases,
            StrategyRuntimeService runtime,
            Runners runners,
            StrategyLogics logics,
            RuntimeStateStore store,
            MarketDataBarsClient history,
            SignalService signals,
            PairRulesClient pairRules,
            StrategyProperties properties,
            Clock clock,
            StrategyMetrics metrics,
            TraceContinuation traces) {
        this.leases = leases;
        this.runtime = runtime;
        this.runners = runners;
        this.logics = logics;
        this.store = store;
        this.history = history;
        this.signals = signals;
        this.pairRules = pairRules;
        this.properties = properties;
        this.clock = clock;
        this.metrics = metrics;
        this.traces = traces;
    }

    @Scheduled(fixedDelayString = "${strategy.runtime.rebalance-interval:5s}")
    public void rebalance() {
        synchronized (lifecycle) {
            if (closed) {
                return;
            }
            try {
                leases.renew();
                Set<String> members = leases.members();
                metrics.members(members.size());
                apply(owned(runtime.running(), members, leases.self()));
            } catch (RuntimeException e) {
                // Redis or the database is unreachable: keep what runs, try again at the next tick. Without a
                // renewed lease the others take these instances over and fence the runners here.
                log.warn("Rebalance failed: {}", e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            metrics.runners(runners.size());
        }
    }

    /** The running instances HRW gives {@code self}, by id. */
    static Map<Long, RunningInstance> owned(List<RunningInstance> running, Set<String> members, String self) {
        Map<Long, RunningInstance> owned = new LinkedHashMap<>();
        for (RunningInstance instance : running) {
            if (self.equals(Hrw.owner(instance.id(), members))) {
                owned.put(instance.id(), instance);
            }
        }
        return owned;
    }

    private void apply(Map<Long, RunningInstance> owned) throws InterruptedException {
        for (StrategyRunner runner : runners.all()) {
            RunningInstance wanted = owned.get(runner.instance().id());
            // Gone (paused, deleted, moved), changed since (paused, edited and started again), or ended on an error /
            // a takeover: stop it here; a wanted one starts again below.
            if (wanted == null || wanted.version() != runner.instance().version() || !runner.alive()) {
                stop(runner);
            }
        }
        for (RunningInstance instance : owned.values()) {
            if (runners.get(instance.id()) == null) {
                StrategyRunner runner = new StrategyRunner(
                        instance,
                        leases.self(),
                        logics,
                        store,
                        history,
                        signals,
                        pairRules,
                        properties.getRuntime(),
                        clock,
                        metrics,
                        traces);
                runners.put(runner);
                runner.start();
                log.info("Running strategy instance {} ({} {})", instance.id(), instance.type(), instance.symbol());
            }
        }
    }

    private void stop(StrategyRunner runner) throws InterruptedException {
        runner.stop();
        if (!runner.awaitStop(STOP_TIMEOUT)) {
            log.warn(
                    "Strategy instance {} did not stop within {}",
                    runner.instance().id(),
                    STOP_TIMEOUT);
        }
        runners.remove(runner.instance().id());
        log.info("Stopped strategy instance {} here", runner.instance().id());
    }

    /**
     * Orderly shutdown: stop the runners and give the lease up, so the others take over at their next rebalance
     * instead of after the lease expired. Runs on {@link ContextClosedEvent}, which comes before the lifecycle beans
     * stop: by {@code @PreDestroy} time the Redis connection factory is already stopped. Waits for a rebalance in
     * flight, and no rebalance runs after it.
     */
    @EventListener(ContextClosedEvent.class)
    public void shutdown() throws InterruptedException {
        synchronized (lifecycle) {
            closed = true;
            for (StrategyRunner runner : runners.all()) {
                stop(runner);
            }
            try {
                leases.leave();
            } catch (RuntimeException e) {
                log.warn("Could not give the lease up: {}", e.toString());
            }
        }
    }
}
