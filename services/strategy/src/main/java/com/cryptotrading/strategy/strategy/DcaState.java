package com.cryptotrading.strategy.strategy;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of a DCA instance (JSON in {@code strategy:state:{id}}).
 *
 * @param anchor the start the schedule belongs to: buys are due at anchor + k x interval
 * @param nextRunAt the next buy not made yet
 * @param retryAt set when the pair rules could not be read: the due buy is tried again then
 */
record DcaState(Instant anchor, Instant nextRunAt, @Nullable Instant retryAt) {}
