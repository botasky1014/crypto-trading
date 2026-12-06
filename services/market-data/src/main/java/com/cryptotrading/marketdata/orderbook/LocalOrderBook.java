package com.cryptotrading.marketdata.orderbook;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * The local order book of one trading pair (design.md 5.2.4): bids in descending, asks in ascending price
 * order. A snapshot replaces the whole book; an update sets the size of each listed level, size 0 removes it.
 * Updates before the first snapshot (or after {@link #invalidate()}) are ignored: without a base they would
 * build a wrong book.
 *
 * <p>Written by the stream thread, read by the publisher and the check job: every method is synchronized.
 */
public final class LocalOrderBook {

    private final String symbol;
    private final TreeMap<BigDecimal, BigDecimal> bids = new TreeMap<>(Collections.reverseOrder());
    private final TreeMap<BigDecimal, BigDecimal> asks = new TreeMap<>();
    private @Nullable Instant time;
    private boolean ready;
    private boolean changed;

    public LocalOrderBook(String symbol) {
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }

    /** Replaces the whole book (snapshot from the stream or the REST API). */
    public synchronized void replace(List<PriceLevel> newBids, List<PriceLevel> newAsks, Instant at) {
        bids.clear();
        asks.clear();
        apply(bids, newBids);
        apply(asks, newAsks);
        time = at;
        ready = true;
        changed = true;
    }

    /**
     * Applies an update.
     *
     * @return {@code false} when ignored because the book waits for a snapshot
     */
    public synchronized boolean update(List<PriceLevel> changedBids, List<PriceLevel> changedAsks, Instant at) {
        if (!ready) {
            return false;
        }
        apply(bids, changedBids);
        apply(asks, changedAsks);
        if (time == null || at.isAfter(time)) {
            time = at;
        }
        changed = true;
        return true;
    }

    /** Drops the book until the next snapshot (e.g. after a reconnect). */
    public synchronized void invalidate() {
        bids.clear();
        asks.clear();
        time = null;
        ready = false;
        changed = false;
    }

    public synchronized boolean isReady() {
        return ready;
    }

    /** The best {@code depth} levels of each side. */
    public synchronized Snapshot top(int depth) {
        return new Snapshot(symbol, time, levels(bids, depth), levels(asks, depth));
    }

    /**
     * The best {@code depth} levels if the book changed since the last call; marks it unchanged.
     *
     * @return {@code null} when nothing changed or the book is not ready
     */
    public synchronized @Nullable Snapshot takeChanged(int depth) {
        if (!ready || !changed) {
            return null;
        }
        changed = false;
        return top(depth);
    }

    private static void apply(NavigableMap<BigDecimal, BigDecimal> side, List<PriceLevel> levels) {
        for (PriceLevel level : levels) {
            if (level.size().signum() == 0) {
                side.remove(level.price());
            } else {
                side.put(level.price(), level.size());
            }
        }
    }

    private static List<PriceLevel> levels(NavigableMap<BigDecimal, BigDecimal> side, int depth) {
        List<PriceLevel> result = new ArrayList<>(Math.min(depth, side.size()));
        for (Map.Entry<BigDecimal, BigDecimal> entry : side.entrySet()) {
            if (result.size() == depth) {
                break;
            }
            result.add(new PriceLevel(entry.getKey(), entry.getValue()));
        }
        return List.copyOf(result);
    }

    /**
     * Best levels of both sides, best first.
     *
     * @param time Alpaca time of the newest snapshot or update, null before the first one
     */
    public record Snapshot(String symbol, @Nullable Instant time, List<PriceLevel> bids, List<PriceLevel> asks) {

        /** Best bid at or above best ask: impossible in a correct book. */
        public boolean isCrossed() {
            return !bids.isEmpty()
                    && !asks.isEmpty()
                    && bids.getFirst().price().compareTo(asks.getFirst().price()) >= 0;
        }
    }
}
