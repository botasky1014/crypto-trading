package com.cryptotrading.strategy.strategy;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dollar-cost averaging (design.md 5.7.1, P7-T07): buys {@code amount} at market every interval, the first buy when
 * the instance is started; buys are due at {@code startedAt + k x interval}.
 *
 * <p>Buys missed while the instance was running (a takeover, an outage) are made up for once: when a timer fires late
 * over several due times, one buy is made for the latest of them. A pause is the user's choice: a start (a new
 * {@code startedAt}) begins a new schedule and nothing is bought for the pause. The signal's trigger time is the due
 * time, so the same buy decided by two owners at once is stored once.
 *
 * <p>The amount is checked against the pair's current minimum order value before each buy (it can rise after the
 * instance was created): below it, the buy is skipped with a warning. When the pair rules cannot be read, the buy is
 * tried again after {@link #RETRY}.
 */
final class DcaLogic implements StrategyLogic {

    private static final Logger log = LoggerFactory.getLogger(DcaLogic.class);

    static final Duration RETRY = Duration.ofMinutes(1);

    static final String BUY = "BUY";

    private final long instanceId;
    private final String symbol;
    private final DcaParams params;
    private final StrategyContext context;
    private final Instant anchor;
    private Instant nextRunAt;
    private @Nullable Instant retryAt;

    /** @param prior the last snapshot; ignored when it belongs to an earlier start */
    DcaLogic(
            long instanceId,
            String symbol,
            Instant startedAt,
            DcaParams params,
            @Nullable DcaState prior,
            StrategyContext context) {
        this.instanceId = instanceId;
        this.symbol = symbol;
        this.params = params;
        this.context = context;
        this.anchor = startedAt;
        if (prior != null && prior.anchor().equals(startedAt)) {
            nextRunAt = prior.nextRunAt();
            retryAt = prior.retryAt();
        } else {
            nextRunAt = startedAt;
        }
    }

    @Override
    public @Nullable BarTimeframe timeframe() {
        return null;
    }

    @Override
    public Instant nextWakeUp() {
        Instant retry = retryAt;
        return retry != null ? retry : nextRunAt;
    }

    @Override
    public void onTimer(Instant now) {
        // A retry is always after the due buy it retries.
        if (now.isBefore(nextWakeUp())) {
            return;
        }
        long length = params.length().toMillis();
        long due = Duration.between(anchor, now).toMillis() / length;
        Instant slot = anchor.plusMillis(due * length);
        long missed = Duration.between(nextRunAt, slot).toMillis() / length;
        Optional<PairRules> rules;
        try {
            rules = context.pairRules(symbol);
        } catch (RuntimeException e) {
            retryAt = now.plus(RETRY);
            log.warn(
                    "DCA instance {}: the pair rules of {} could not be read, the buy due at {} is tried again at {}: {}",
                    instanceId,
                    symbol,
                    slot,
                    retryAt,
                    e.toString());
            return;
        }
        retryAt = null;
        nextRunAt = slot.plus(params.length());
        if (rules.isEmpty()) {
            log.warn("DCA instance {}: {} is not tradable, the buy due at {} is skipped", instanceId, symbol, slot);
            return;
        }
        BigDecimal minimum = StrategyParams.minNotional(rules.get());
        if (Decimals.lt(params.amount(), minimum)) {
            log.warn(
                    "DCA instance {}: the amount {} is below the minimum order value {} of {}, the buy due at {} is"
                            + " skipped",
                    instanceId,
                    params.amount().toPlainString(),
                    minimum.toPlainString(),
                    symbol,
                    slot);
            return;
        }
        String reason = "scheduled buy every " + params.interval()
                + (missed > 0 ? " (once for " + (missed + 1) + " due buys missed)" : "");
        context.emit(new SignalDraft(BUY, BUY, "MARKET", null, params.amount(), null, reason, slot));
    }

    @Override
    public String state() {
        return MaCrossLogicFactory.JSON.writeValueAsString(snapshot());
    }

    DcaState snapshot() {
        return new DcaState(anchor, nextRunAt, retryAt);
    }
}
