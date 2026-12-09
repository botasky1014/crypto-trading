package com.cryptotrading.strategy.strategy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of a grid instance (JSON in {@code strategy:state:{id}}).
 *
 * @param anchor the start the cells were last laid out or resumed for; null before the first layout
 * @param params the parameters the levels belong to (a grid edited while paused is laid out again)
 * @param levels level prices, lowest first ({@code gridCount + 1}); null before the first layout
 * @param cells one per pair of adjacent levels: cell j buys at level j and sells at level j + 1
 * @param windowStart start of the current batch window
 * @param placedInWindow orders placed in it
 * @param wakeAt the next timer
 * @param inRange whether the last price read was within [lower, upper]; null before the first read
 */
record GridState(
        @Nullable Instant anchor,
        GridParams params,
        @Nullable List<BigDecimal> levels,
        List<Cell> cells,
        Instant windowStart,
        int placedInWindow,
        Instant wakeAt,
        @Nullable Boolean inRange) {

    /** Where a cell is: holding USD (IDLE, BUY_*) or the coin it bought (SELL_*). */
    enum Phase {
        /** Above the price when laid out: no order (only USD is used, design decision P7-T08). */
        IDLE,
        BUY_WAIT,
        BUY_OPEN,
        SELL_WAIT,
        SELL_OPEN
    }

    /**
     * One cell.
     *
     * @param signalId the open order's signal (*_OPEN), or the signal before the waiting order (*_WAIT; null for the
     *     first order of a layout): the next signal's id is derived from it, so a decision taken again after a
     *     takeover gets the same id
     * @param qty quantity to sell (SELL_*); null for buys ({@code qtyPerGrid})
     * @param retryAt a waiting order is not placed before this (after a rejection)
     */
    record Cell(
            Phase phase,
            @Nullable String signalId,
            @Nullable BigDecimal qty,
            @Nullable Instant retryAt) {

        static final Cell IDLE = new Cell(Phase.IDLE, null, null, null);

        boolean open() {
            return phase == Phase.BUY_OPEN || phase == Phase.SELL_OPEN;
        }

        boolean waiting() {
            return phase == Phase.BUY_WAIT || phase == Phase.SELL_WAIT;
        }
    }
}
