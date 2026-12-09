package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Moving average crossover (design.md 5.7.1, P7-T06): when the fast simple moving average of the closes crosses above
 * the slow one, buy {@code amount} at market; when it crosses below, sell the whole position this instance bought
 * (its own fills, recognized by the signal ids on the order events).
 *
 * <p>Only closed bars count (no look-ahead): a bar is closed once a bar with a later start arrives, or
 * {@link #CLOSE_GRACE} after its end without one. Updates of the open bar replace it; bars at or before the last closed
 * one are ignored, so repeated bars never decide twice. A cross is acted on only when its bar closed after the
 * instance was (re)started ({@code armedAt}: warm-up history and bars of a pause decide nothing) and at most
 * {@link #maxSignalAge} ago (a long outage does not trade old crosses). Signal ids come from the bar's close time, so
 * the same cross seen again after a takeover is stored once.
 */
final class MaCrossLogic implements StrategyLogic {

    private static final Logger log = LoggerFactory.getLogger(MaCrossLogic.class);

    /** How long after its end an open bar waits for the next one before it counts as closed. */
    static final Duration CLOSE_GRACE = Duration.ofMinutes(2);

    /** Order statuses after which no more fills come. */
    static final Set<String> FINAL = Set.of("FILLED", "CANCELED", "EXPIRED", "REJECTED");

    static final String BUY = "BUY";
    static final String SELL = "SELL";

    private static final int SCALE = 18;

    private final long instanceId;
    private final MaCrossParams params;
    private final StrategyContext context;
    private final Duration maxSignalAge;
    private final boolean barsDropped;

    private final List<BigDecimal> closes;
    private @Nullable Instant lastClosedStart;
    private @Nullable Instant openStart;
    private @Nullable BigDecimal openClose;
    private BigDecimal position;
    private final Map<String, MaCrossState.Pending> pending;
    private final Instant armedAt;
    private final long version;

    /**
     * @param prior the last snapshot; null for an instance that never ran
     * @param version row version of the instance: a different one than the snapshot's means it was paused and
     *     started again, so it is armed anew (and starts over with its bars if the bar parameters changed)
     */
    MaCrossLogic(
            long instanceId,
            long version,
            MaCrossParams params,
            @Nullable MaCrossState prior,
            StrategyContext context) {
        this.instanceId = instanceId;
        this.version = version;
        this.params = params;
        this.context = context;
        this.maxSignalAge = params.timeframe().length().multipliedBy(2);
        if (prior == null) {
            closes = new ArrayList<>();
            position = BigDecimal.ZERO;
            pending = new LinkedHashMap<>();
            armedAt = context.now();
            barsDropped = false;
            return;
        }
        position = prior.position();
        pending = new LinkedHashMap<>(prior.pending());
        armedAt = prior.version() == version ? prior.armedAt() : context.now();
        barsDropped = !params.barKey().equals(prior.barKey());
        if (barsDropped) {
            closes = new ArrayList<>();
        } else {
            closes = new ArrayList<>(prior.closes());
            lastClosedStart = prior.lastClosedStart();
            openStart = prior.openStart();
            openClose = prior.openClose();
        }
    }

    @Override
    public BarTimeframe timeframe() {
        return params.timeframe();
    }

    /** The slow average of the previous bar needs slowPeriod + 1 closed bars; one more is the open bar. */
    @Override
    public int warmupBars() {
        return params.slowPeriod() + 2;
    }

    @Override
    public @Nullable Instant resumeFrom(@Nullable Instant lastBarStart) {
        return barsDropped ? null : lastBarStart;
    }

    @Override
    public void onBar(BarData bar) {
        Instant closed = lastClosedStart;
        if (closed != null && !bar.start().isAfter(closed)) {
            return;
        }
        Instant open = openStart;
        if (open != null && bar.start().isAfter(open)) {
            close(open, Objects.requireNonNull(openClose));
        }
        openStart = bar.start();
        openClose = bar.close();
    }

    @Override
    public @Nullable Instant nextWakeUp() {
        Instant open = openStart;
        return open == null ? null : open.plus(params.timeframe().length()).plus(CLOSE_GRACE);
    }

    @Override
    public void onTimer(Instant now) {
        Instant open = openStart;
        if (open != null && !now.isBefore(open.plus(params.timeframe().length()).plus(CLOSE_GRACE))) {
            close(open, Objects.requireNonNull(openClose));
            openStart = null;
            openClose = null;
        }
    }

    @Override
    public void onOrder(OrderUpdate update) {
        String key = update.idempotencyKey();
        MaCrossState.Pending order = key == null ? null : pending.get(key);
        if (key == null || order == null) {
            return;
        }
        // Cumulative quantity: repeated or reordered events change nothing twice.
        BigDecimal delta = update.filledQty().subtract(order.filled());
        if (delta.signum() > 0) {
            position = BUY.equals(order.side())
                    ? position.add(delta)
                    : position.subtract(delta).max(BigDecimal.ZERO);
            pending.put(key, new MaCrossState.Pending(order.side(), update.filledQty()));
        }
        if (FINAL.contains(update.status())) {
            pending.remove(key);
        }
    }

    @Override
    public String state() {
        return MaCrossLogicFactory.JSON.writeValueAsString(snapshot());
    }

    MaCrossState snapshot() {
        return new MaCrossState(
                version,
                armedAt,
                params.barKey(),
                List.copyOf(closes),
                lastClosedStart,
                openStart,
                openClose,
                position,
                Map.copyOf(pending));
    }

    BigDecimal position() {
        return position;
    }

    private void close(Instant start, BigDecimal close) {
        closes.add(close);
        int keep = params.slowPeriod() + 1;
        while (closes.size() > keep) {
            closes.removeFirst();
        }
        lastClosedStart = start;
        decide(start.plus(params.timeframe().length()));
    }

    private void decide(Instant closeTime) {
        int n = closes.size();
        int fast = params.fastPeriod();
        int slow = params.slowPeriod();
        if (n < slow + 1) {
            return;
        }
        BigDecimal fastNow = average(n - fast, n);
        BigDecimal slowNow = average(n - slow, n);
        BigDecimal fastBefore = average(n - 1 - fast, n - 1);
        BigDecimal slowBefore = average(n - 1 - slow, n - 1);
        boolean up = fastBefore.compareTo(slowBefore) <= 0 && fastNow.compareTo(slowNow) > 0;
        boolean down = fastBefore.compareTo(slowBefore) >= 0 && fastNow.compareTo(slowNow) < 0;
        if (!up && !down) {
            return;
        }
        if (closeTime.isBefore(armedAt)) {
            return;
        }
        if (Duration.between(closeTime, context.now()).compareTo(maxSignalAge) > 0) {
            log.info(
                    "Strategy instance {}: not acting on the cross of the bar closed at {} (too old)",
                    instanceId,
                    closeTime);
            return;
        }
        String averages = "SMA(" + fast + ")=" + fastNow.stripTrailingZeros().toPlainString() + ", SMA(" + slow + ")="
                + slowNow.stripTrailingZeros().toPlainString();
        if (up) {
            String id = context.emit(new SignalDraft(
                    BUY,
                    BUY,
                    "MARKET",
                    null,
                    params.amount(),
                    null,
                    "fast average crossed above slow: " + averages,
                    closeTime));
            pending.putIfAbsent(id, new MaCrossState.Pending(BUY, BigDecimal.ZERO));
        } else if (position.signum() > 0) {
            String id = context.emit(new SignalDraft(
                    SELL,
                    SELL,
                    "MARKET",
                    position.stripTrailingZeros(),
                    null,
                    null,
                    "fast average crossed below slow: " + averages,
                    closeTime));
            pending.putIfAbsent(id, new MaCrossState.Pending(SELL, BigDecimal.ZERO));
        }
    }

    /** Mean of closes[from, to). */
    private BigDecimal average(int from, int to) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = from; i < to; i++) {
            sum = sum.add(closes.get(i));
        }
        return sum.divide(BigDecimal.valueOf((long) to - from), SCALE, RoundingMode.HALF_EVEN);
    }
}
