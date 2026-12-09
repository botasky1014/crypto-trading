package com.cryptotrading.strategy.strategy;

import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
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

    /** The pair's last trade price ({@code md:last}); empty when unknown. Throws when it cannot be read (Redis). */
    Optional<BigDecimal> lastPrice(String symbol);

    /**
     * The latest order status of each of these signals of the instance (P7-T08): from the placement and the order
     * events, so a status reached while no runner listened (a takeover, a pause) is known too. Signals without an
     * order status yet are left out.
     */
    Map<String, String> orderStatuses(Collection<String> signalIds);
}
