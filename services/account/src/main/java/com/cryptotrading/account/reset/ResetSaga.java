package com.cryptotrading.account.reset;

import com.cryptotrading.account.client.LedgerClient;
import com.cryptotrading.account.client.OrderClient;
import com.cryptotrading.account.client.ResetRedisClient;
import com.cryptotrading.account.client.StrategyClient;
import com.cryptotrading.account.config.ResetProperties;
import com.cryptotrading.account.model.dto.AssetSellRules;
import com.cryptotrading.account.model.entity.AccountReset;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.model.enums.ResetStep;
import com.cryptotrading.account.service.impl.ResetRecords;
import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.api.ledger.ResetAccountResponse;
import com.cryptotrading.api.order.CancelAllResponse;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.common.core.money.Decimals;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

/**
 * Runs an account reset step by step (design.md 5.1.2, P6-T07). Every step is safe to repeat: the Redis key and the
 * profile status are set again, cancel-all is idempotent, the sells of a round use idempotency keys derived from the
 * reset, round and asset (repeating them returns the same orders), ledger's reset is idempotent per reset id, and the
 * finish clears the key before it marks the reset done. A step that has to wait (open orders, unsettled fills) or
 * fails is tried again every poll interval; after {@code max-run-time} the instance stops and the recovery job
 * continues the reset once it has been quiet for {@code stuck-after}.
 *
 * <p>Sells: in each round, market IOC orders of every non-USD balance whose available amount, rounded down to the pair's quantity
 * increment, reaches the minimum order size; at most {@code sell-rounds} rounds. Whatever is left afterwards (dust,
 * or what could not be sold) goes to PLATFORM in ledger's reset (decided 2026-12-09).
 */
@Component
public class ResetSaga {

    /** Audit actor of what the reset does (P6-T07). */
    public static final String ACTOR = AuditContext.SYSTEM_PREFIX + "account-reset";

    private static final Logger log = LoggerFactory.getLogger(ResetSaga.class);

    private final ResetRecords records;
    private final OrderClient orders;
    private final LedgerClient ledger;
    private final StrategyClient strategies;
    private final ResetRedisClient redis;
    private final ResetProperties properties;
    private final ExecutorService executor;
    private final Clock clock;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public ResetSaga(
            ResetRecords records,
            OrderClient orders,
            LedgerClient ledger,
            StrategyClient strategies,
            ResetRedisClient redis,
            ResetProperties properties,
            @Qualifier("resetExecutor") ExecutorService executor,
            ObjectProvider<Clock> clock) {
        this.records = records;
        this.orders = orders;
        this.ledger = ledger;
        this.strategies = strategies;
        this.redis = redis;
        this.properties = properties;
        this.executor = executor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /** Runs the reset in the background, unless this instance runs it already. */
    public void launch(long id) {
        if (!running.add(id)) {
            return;
        }
        executor.execute(() -> {
            try {
                AuditContext.runAsSystem(ACTOR, () -> run(id));
            } catch (RuntimeException e) {
                log.error("Reset {} stopped", id, e);
            } finally {
                running.remove(id);
            }
        });
    }

    /** Runs steps until the reset is done, another instance took it over, or {@code max-run-time} is over. */
    void run(long id) {
        Instant deadline = clock.instant().plus(properties.getMaxRunTime());
        while (clock.instant().isBefore(deadline)) {
            AccountReset reset = records.get(id);
            if (reset == null || reset.getStatus() == ResetStatus.DONE) {
                return;
            }
            records.heartbeat(id);
            boolean advanced;
            try {
                advanced = AuditContext.callOnBehalfOf(Objects.requireNonNull(reset.getUserId()), () -> step(reset));
            } catch (ResetRecords.StaleResetException e) {
                log.info("{}; stopping here", e.getMessage());
                return;
            } catch (RuntimeException e) {
                log.warn("Reset {} step {} failed, trying again: {}", id, reset.getStep(), e.toString());
                records.failed(id, reset.getStep() + ": " + e);
                advanced = false;
            }
            if (!advanced && !pause()) {
                return;
            }
        }
        log.info("Reset {} still running after {}; the recovery job continues it", id, properties.getMaxRunTime());
    }

    /** One step; true when the reset moved on, false when it has to wait. */
    private boolean step(AccountReset reset) {
        String userId = Objects.requireNonNull(reset.getUserId());
        return switch (reset.getStep()) {
            case SET_STATUS -> {
                redis.markResetting(userId);
                records.statusSet(reset, "RESETTING");
                yield true;
            }
            case CANCEL_ORDERS -> cancelOrders(reset, userId);
            case SELL_ASSETS -> sell(reset, userId);
            case LEDGER_RESET -> ledgerReset(reset, userId);
            case PAUSE_STRATEGIES -> {
                boolean paused = strategies.pauseAll(userId);
                records.advance(reset, ResetStep.FINISH, paused ? "paused" : "skipped: strategy not deployed");
                yield true;
            }
            case FINISH -> {
                // The key first: a reset marked done must never leave the user blocked.
                redis.clearResetting(userId);
                redis.notifyResetDone(userId);
                records.finish(reset);
                log.info("Reset {} of user {} done: {}", reset.getId(), userId, reset.getFundingStatus());
                yield true;
            }
            case DONE -> true;
        };
    }

    private boolean cancelOrders(AccountReset reset, String userId) {
        CancelAllResponse response = orders.cancelAll(userId);
        if (response.openOrders() > 0) {
            return false;
        }
        records.advance(reset, ResetStep.SELL_ASSETS, "no open orders");
        return true;
    }

    private boolean sell(AccountReset reset, String userId) {
        List<BalanceResponse> balances = ledger.balances(userId);
        if (balances.stream().anyMatch(b -> Decimals.isPositive(b.frozen()))) {
            // Orders still open or their fills not settled yet (ledger releases the freeze after settling).
            return false;
        }
        List<Sell> sells = sellable(balances);
        int round = reset.getSellRound();
        if (sells.isEmpty() || round >= properties.getSellRounds()) {
            records.advance(
                    reset,
                    ResetStep.LEDGER_RESET,
                    sells.isEmpty()
                            ? "nothing left to sell after " + round + " round(s)"
                            : "left for PLATFORM after " + round + " round(s): " + sells);
            return true;
        }
        List<String> placed = new ArrayList<>();
        for (Sell sell : sells) {
            UUID key = UUID.nameUUIDFromBytes(
                    ("reset:" + reset.getId() + ":" + round + ":" + sell.asset()).getBytes(StandardCharsets.UTF_8));
            SystemOrderResponse order = orders.resetSell(userId, key, sell.symbol(), sell.qty());
            placed.add(sell.asset() + " " + sell.qty().toPlainString() + " #" + order.orderId() + " " + order.status()
                    + (order.rejectReason() == null ? "" : " " + order.rejectReason()));
        }
        // The round is stored once its orders are placed: the next round waits above until they are settled (their
        // freezes released). Placing again before it is stored repeats the same keys, so no order is doubled.
        records.nextRound(reset, String.join(", ", placed));
        return true;
    }

    private List<Sell> sellable(List<BalanceResponse> balances) {
        List<Sell> sells = new ArrayList<>();
        for (BalanceResponse balance : balances) {
            if ("USD".equals(balance.asset()) || !Decimals.isPositive(balance.available())) {
                continue;
            }
            String symbol = balance.asset() + "/USD";
            AssetSellRules rules = redis.sellRules(symbol).orElse(null);
            if (rules == null) {
                continue;
            }
            BigDecimal qty = Decimals.roundDown(balance.available(), rules.qtyIncrement());
            if (Decimals.ge(qty, rules.minOrderSize()) && Decimals.isPositive(qty)) {
                sells.add(new Sell(balance.asset(), symbol, qty.stripTrailingZeros()));
            }
        }
        return sells;
    }

    private boolean ledgerReset(AccountReset reset, String userId) {
        ResetAccountResponse response;
        try {
            response = ledger.reset(userId, Objects.requireNonNull(reset.getId()));
        } catch (HttpClientErrorException.Conflict e) {
            // RESET_NOT_READY: something is still frozen.
            return false;
        }
        records.ledgerReset(
                reset, response.fundingStatus(), response.fundingStatus().name());
        return true;
    }

    /** @return false when interrupted (shutdown) */
    private boolean pause() {
        try {
            Thread.sleep(properties.getPollInterval());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private record Sell(String asset, String symbol, BigDecimal qty) {}
}
