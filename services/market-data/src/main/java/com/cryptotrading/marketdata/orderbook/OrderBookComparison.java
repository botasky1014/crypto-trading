package com.cryptotrading.marketdata.orderbook;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares the local book with Alpaca's REST snapshot (design.md 5.2.4). The two are taken at slightly different
 * moments, so sizes are not compared; the measure is the share of the REST snapshot's price levels (best
 * {@code depth} per side) that the local best levels do not have. A crossed local book always fails.
 *
 * @param bidMismatch share of missing bid prices, 0 to 1
 * @param askMismatch share of missing ask prices, 0 to 1
 */
public record OrderBookComparison(boolean crossed, double bidMismatch, double askMismatch) {

    public static OrderBookComparison of(
            LocalOrderBook.Snapshot local, List<PriceLevel> remoteBids, List<PriceLevel> remoteAsks, int depth) {
        return new OrderBookComparison(
                local.isCrossed(),
                mismatch(local.bids(), remoteBids, depth),
                mismatch(local.asks(), remoteAsks, depth));
    }

    /** Whether the local book is wrong enough to be rebuilt. */
    public boolean exceeds(double maxMismatch) {
        return crossed || bidMismatch > maxMismatch || askMismatch > maxMismatch;
    }

    private static double mismatch(List<PriceLevel> local, List<PriceLevel> remote, int depth) {
        List<PriceLevel> expected = remote.subList(0, Math.min(depth, remote.size()));
        if (expected.isEmpty()) {
            return 0;
        }
        // compareTo-based set: 100.0 and 100.00 are the same price.
        Set<BigDecimal> localPrices = new TreeSet<>();
        local.stream().limit(depth).forEach(level -> localPrices.add(level.price()));
        long missing = expected.stream()
                .filter(level -> !localPrices.contains(level.price()))
                .count();
        return (double) missing / expected.size();
    }
}
