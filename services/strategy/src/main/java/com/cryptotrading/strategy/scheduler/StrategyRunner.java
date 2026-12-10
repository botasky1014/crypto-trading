package com.cryptotrading.strategy.scheduler;

import com.cryptotrading.common.observability.metrics.StrategyMetrics;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.strategy.client.MarketDataBarsClient;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.client.RuntimeStateStore;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.RuntimeSnapshot;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import com.cryptotrading.strategy.service.SignalService;
import com.cryptotrading.strategy.strategy.SignalIds;
import com.cryptotrading.strategy.strategy.StrategyContext;
import com.cryptotrading.strategy.strategy.StrategyLogic;
import com.cryptotrading.strategy.strategy.StrategyLogics;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One running strategy instance on its own virtual thread (design.md 5.7.2). Events (bars, order events) wait in the
 * instance's queue and are handled one at a time; timers run when the logic's next wake-up is reached. After every
 * event the state is written to the snapshot.
 *
 * <p>Start: load the snapshot, claim it, create the logic from it, read the bars missed since the snapshot's last bar
 * from market-data (or the warm-up bars when there is no snapshot), then go on with the live bars. Live bars that
 * arrive meanwhile wait in the queue; bars older than the last processed one are skipped, a bar with the same start
 * replaces it.
 *
 * <p>Stops when told to, when another service instance claimed the snapshot (it took the instance over), or on an
 * error; the scheduler starts it again at the next rebalance if the instance is still this service instance's.
 */
final class StrategyRunner {

    private static final Logger log = LoggerFactory.getLogger(StrategyRunner.class);

    static final String SPAN = "strategy event";

    private final RunningInstance instance;
    private final String owner;
    private final StrategyLogics logics;
    private final RuntimeStateStore store;
    private final MarketDataBarsClient history;
    private final SignalService signals;
    private final PairRulesClient pairRules;
    private final StrategyProperties.RuntimeSettings settings;
    private final Clock clock;
    private final StrategyMetrics metrics;
    private final TraceContinuation traces;
    private final BlockingQueue<Queued> queue;

    /** Bars the logic reads; null until the logic exists (bars of the pair are queued meanwhile). */
    private volatile @Nullable BarTimeframe timeframe;

    private volatile boolean stopped;
    private volatile @Nullable Thread thread;

    // Only touched on the runner's thread.
    private @Nullable StrategyLogic logic;
    private @Nullable Instant lastBarStart;
    private @Nullable Instant nextHistoryPoll;
    private Instant lastSave = Instant.EPOCH;

    StrategyRunner(
            RunningInstance instance,
            String owner,
            StrategyLogics logics,
            RuntimeStateStore store,
            MarketDataBarsClient history,
            SignalService signals,
            PairRulesClient pairRules,
            StrategyProperties.RuntimeSettings settings,
            Clock clock,
            StrategyMetrics metrics,
            TraceContinuation traces) {
        this.instance = instance;
        this.owner = owner;
        this.logics = logics;
        this.store = store;
        this.history = history;
        this.signals = signals;
        this.pairRules = pairRules;
        this.settings = settings;
        this.clock = clock;
        this.metrics = metrics;
        this.traces = traces;
        this.queue = new ArrayBlockingQueue<>(settings.getQueueCapacity());
    }

    RunningInstance instance() {
        return instance;
    }

    void start() {
        thread = Thread.ofVirtual().name("strategy-" + instance.id()).start(this::run);
    }

    /** Asks the runner to stop after the current event. */
    void stop() {
        stopped = true;
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
    }

    /** Waits until the runner's thread ended; false on timeout. */
    boolean awaitStop(Duration timeout) throws InterruptedException {
        Thread running = thread;
        return running == null || running.join(timeout);
    }

    boolean alive() {
        Thread running = thread;
        return running != null && running.isAlive();
    }

    /** A live bar (Kafka listener thread). */
    void offerBar(BarData bar) {
        BarTimeframe wanted = timeframe;
        if (instance.symbol().equals(bar.symbol()) && (wanted == null || wanted == bar.timeframe())) {
            enqueue(bar);
        }
    }

    /** An order event (Kafka listener thread): only those of the instance's user and pair. */
    void offerOrder(OrderUpdate update) {
        if (instance.userId().equals(update.userId()) && instance.symbol().equals(update.symbol())) {
            enqueue(update);
        }
    }

    private void enqueue(Object event) {
        // The trace of the Kafka record (a bar, an order event) goes with the event to the runner's thread, so a
        // signal emitted for it is in the same trace (P8-T02, design.md 9.5).
        if (!stopped && !queue.offer(new Queued(event, traces.currentTraceParent()))) {
            log.warn("Queue of strategy instance {} is full: dropping {}", instance.id(), event);
        }
    }

    /** An event and the trace it arrived in (null without tracing). */
    private record Queued(Object event, @Nullable String traceParent) {}

    private void run() {
        try {
            RuntimeSnapshot snapshot = store.load(instance.id());
            store.claim(instance.id(), owner);
            StrategyLogic created = logics.create(instance, snapshot == null ? null : snapshot.state(), new Context());
            logic = created;
            lastBarStart = created.resumeFrom(snapshot == null ? null : snapshot.lastBarStart());
            timeframe = created.timeframe();
            catchUp(created);
            scheduleHistoryPoll(clock.instant());
            if (save()) {
                loop(created);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            if (stopped) {
                log.debug("Strategy instance {} stopped during a call: {}", instance.id(), e.toString());
            } else {
                metrics.runnerFailed();
                log.error("Strategy instance {} failed; it starts again at the next rebalance", instance.id(), e);
            }
        }
    }

    private void loop(StrategyLogic current) throws InterruptedException {
        while (!stopped) {
            Instant now = clock.instant();
            long waitMillis = Duration.between(now, nextWake(current)).toMillis();
            // A due timer goes before waiting events, so a busy pair cannot hold it back.
            Queued queued = waitMillis > 0 ? queue.poll(waitMillis, TimeUnit.MILLISECONDS) : null;
            if (stopped) {
                return;
            }
            if (queued != null) {
                traces.inSpan(SPAN, queued.traceParent(), () -> handle(current, queued.event()));
            } else {
                wake(current, clock.instant());
            }
            if (!save()) {
                return;
            }
        }
    }

    private void handle(StrategyLogic current, Object event) {
        switch (event) {
            case BarData bar -> apply(current, bar);
            case OrderUpdate update -> current.onOrder(update);
            default -> log.warn("Strategy instance {}: unexpected event {}", instance.id(), event);
        }
    }

    /** Timers that are due: the logic's wake-up, the history poll of daily bars; a heartbeat just saves. */
    private void wake(StrategyLogic current, Instant now) {
        Instant logicWake = current.nextWakeUp();
        if (logicWake != null && !now.isBefore(logicWake)) {
            current.onTimer(now);
        }
        Instant poll = nextHistoryPoll;
        if (poll != null && !now.isBefore(poll)) {
            catchUp(current);
            scheduleHistoryPoll(now);
        }
    }

    private Instant nextWake(StrategyLogic current) {
        Instant wake = lastSave.plus(settings.getHeartbeat());
        Instant logicWake = current.nextWakeUp();
        if (logicWake != null && logicWake.isBefore(wake)) {
            wake = logicWake;
        }
        Instant poll = nextHistoryPoll;
        if (poll != null && poll.isBefore(wake)) {
            wake = poll;
        }
        return wake;
    }

    /** Bars that are not on Kafka (daily) are read once each period ended, plus a delay. */
    private void scheduleHistoryPoll(Instant now) {
        BarTimeframe wanted = timeframe;
        if (wanted == null || wanted.live()) {
            nextHistoryPoll = null;
            return;
        }
        long length = wanted.length().toMillis();
        Instant periodStart = Instant.ofEpochMilli(now.toEpochMilli() - Math.floorMod(now.toEpochMilli(), length));
        Instant due = periodStart.plus(settings.getHistoryPollDelay());
        nextHistoryPoll = now.isBefore(due) ? due : due.plusMillis(length);
    }

    /** Reads the bars missed since the last processed one (or the warm-up bars) and applies them in order. */
    private void catchUp(StrategyLogic current) {
        BarTimeframe wanted = current.timeframe();
        if (wanted == null) {
            return;
        }
        List<BarData> bars = readHistory(current, wanted);
        int applied = 0;
        for (BarData bar : bars) {
            if (apply(current, bar)) {
                applied++;
            }
        }
        metrics.catchUpBars(applied);
        log.debug("Strategy instance {}: {} bars from history", instance.id(), applied);
    }

    private List<BarData> readHistory(StrategyLogic current, BarTimeframe wanted) {
        Instant from = lastBarStart;
        int warmup = current.warmupBars();
        if (from == null && warmup <= 0 && wanted.live()) {
            return List.of();
        }
        int attempts = Math.max(1, settings.getHistoryAttempts());
        for (int attempt = 1; ; attempt++) {
            try {
                return from != null
                        ? history.since(instance.symbol(), wanted, from)
                        // Daily bars without a snapshot: the last two (the one that just ended and the new one).
                        : history.latest(instance.symbol(), wanted, Math.max(warmup, 2));
            } catch (RuntimeException e) {
                if (stopped || attempt >= attempts) {
                    log.warn(
                            "Strategy instance {}: no bar history from market-data ({}); going on with live bars",
                            instance.id(),
                            e.toString());
                    return List.of();
                }
                try {
                    Thread.sleep(Duration.ofSeconds(attempt));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return List.of();
                }
            }
        }
    }

    /** Applies a bar unless it is older than the last one; true when applied. */
    private boolean apply(StrategyLogic current, BarData bar) {
        if (bar.timeframe() != current.timeframe() || !instance.symbol().equals(bar.symbol())) {
            return false;
        }
        Instant last = lastBarStart;
        if (last != null && bar.start().isBefore(last)) {
            return false;
        }
        current.onBar(bar);
        lastBarStart = bar.start();
        return true;
    }

    /** Writes the snapshot; false (and the runner stops) when another service instance claimed it. */
    private boolean save() {
        Instant now = clock.instant();
        String state = Objects.requireNonNull(logic, "logic").state();
        if (store.save(instance.id(), owner, lastBarStart, state, now)) {
            lastSave = now;
            return true;
        }
        metrics.runnerFenced();
        log.info("Strategy instance {} was taken over by another service instance; stopping here", instance.id());
        stopped = true;
        return false;
    }

    /** The logic's view of the runner: the clock and the signal table. */
    private final class Context implements StrategyContext {

        @Override
        public Instant now() {
            return clock.instant();
        }

        @Override
        public String emit(SignalDraft signal) {
            String key = signal.key();
            String id = key != null
                    ? SignalIds.of(instance.id(), key)
                    : SignalIds.of(instance.id(), signal.triggeredAt(), signal.action());
            signals.record(instance, id, signal);
            return id;
        }

        @Override
        public Optional<PairRules> pairRules(String symbol) {
            return pairRules.find(symbol);
        }

        @Override
        public Optional<BigDecimal> lastPrice(String symbol) {
            return pairRules.lastPrice(symbol);
        }

        @Override
        public Map<String, String> orderStatuses(Collection<String> signalIds) {
            return signals.orderStatuses(signalIds);
        }
    }
}
