package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.SignalDraft;
import java.time.Instant;

/** What a running instance's logic can use besides its events (given by the runner, on the runner's thread). */
public interface StrategyContext {

    /** Current time. */
    Instant now();

    /**
     * Stores a signal (once per id: a repeated decision is not stored again) and returns its id, by which the logic
     * recognizes the order events of the order placed for it ({@code OrderUpdate.idempotencyKey}).
     */
    String emit(SignalDraft signal);
}
