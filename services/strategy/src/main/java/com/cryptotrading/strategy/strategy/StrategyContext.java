package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import java.time.Instant;
import java.util.Optional;

/** What a running instance's logic can use besides its events (given by the runner, on the runner's thread). */
public interface StrategyContext {

    /** Current time. */
    Instant now();

    /**
     * Stores a signal (once per id: a repeated decision is not stored again) and returns its id, by which the logic
     * recognizes the order events of the order placed for it ({@code OrderUpdate.idempotencyKey}).
     */
    String emit(SignalDraft signal);

    /**
     * The pair's current rules from market-data ({@code md:assets}); empty when the pair is not tradable. Throws when
     * they cannot be read (Redis).
     */
    Optional<PairRules> pairRules(String symbol);
}
