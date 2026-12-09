package com.cryptotrading.strategy.strategy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of a MA_CROSS instance (JSON in {@code strategy:state:{id}}).
 *
 * @param version row version of the instance the state was armed for
 * @param armedAt crosses of bars that closed before this are not acted on
 * @param barKey timeframe and periods the closes belong to
 * @param closes the last slowPeriod + 1 closes, oldest first
 * @param position base asset bought by this instance's own orders and not sold yet
 * @param pending orders of this instance's signals that may still fill, by signal id
 */
record MaCrossState(
        long version,
        Instant armedAt,
        String barKey,
        List<BigDecimal> closes,
        @Nullable Instant lastClosedStart,
        @Nullable Instant openStart,
        @Nullable BigDecimal openClose,
        BigDecimal position,
        Map<String, Pending> pending) {

    /**
     * @param side BUY / SELL
     * @param filled cumulative filled quantity seen so far
     */
    record Pending(String side, BigDecimal filled) {}
}
