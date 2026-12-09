package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.dto.OrderUpdate;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The behavior of one running instance (design.md 5.7.2). Every method is called on the instance's own virtual thread,
 * one event at a time, so implementations need no locking; after each event the runner snapshots {@link #state()}.
 */
public interface StrategyLogic {

    /** Bars this instance reads, live and in the catch-up after a takeover; null when it reads none. */
    @Nullable
    BarTimeframe timeframe();

    /**
     * Where the catch-up starts, given the last bar of the snapshot: by default there. A logic that dropped its bar
     * history (e.g. its parameters changed while paused) returns null to get its warm-up bars instead.
     */
    default @Nullable Instant resumeFrom(@Nullable Instant lastBarStart) {
        return lastBarStart;
    }

    /** Bars read before the first event of an instance without a snapshot (e.g. the slow average's length). */
    default int warmupBars() {
        return 0;
    }

    /**
     * A bar of {@link #timeframe()}, in start order. A bar with the same start as the previous one replaces it (the
     * bar was still open): the catch-up starts again at the last bar of the snapshot.
     */
    default void onBar(BarData bar) {}

    /** An order event of the instance's user and pair. */
    default void onOrder(OrderUpdate update) {}

    /** When {@link #onTimer} should run next; null for never. */
    default @Nullable Instant nextWakeUp() {
        return null;
    }

    /** Called once {@link #nextWakeUp()} is reached (possibly late, e.g. after a takeover). */
    default void onTimer(Instant now) {}

    /** The state to snapshot, as JSON; the factory gets it back when the instance is taken over. */
    String state();
}
