package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.api.order.SystemOrderRequest;
import com.cryptotrading.api.order.SystemOrderResponse;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.strategy.StrategySignal;
import com.cryptotrading.strategy.client.LedgerBalancesClient;
import com.cryptotrading.strategy.client.OrderPlacementClient;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.mapper.SignalMapper;
import com.cryptotrading.strategy.mapper.StrategyInstanceMapper;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.entity.Signal;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.service.SignalExecutionService;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/**
 * Places the orders of signals through order's internal API ({@code source = STRATEGY}, the signal id as
 * Idempotency-Key; order audits them as {@code system:strategy} on behalf of the user). Market orders are IOC, limit
 * orders GTC. A sell is capped at the user's available balance of the base asset (a strategy's recorded position
 * includes the fee taken from the bought coin), rounded down to the pair's {@code qtyIncrement}; below the pair's
 * {@code minOrderSize} it is skipped.
 */
@Service
public class SignalExecutionServiceImpl implements SignalExecutionService {

    private static final Logger log = LoggerFactory.getLogger(SignalExecutionServiceImpl.class);

    static final String ACTOR = "system:strategy";
    static final String SKIPPED = "SKIPPED";
    static final String INVALID = "INVALID";

    private final OrderPlacementClient orders;
    private final LedgerBalancesClient balances;
    private final PairRulesClient pairRules;
    private final SignalMapper signals;
    private final StrategyInstanceMapper instances;
    private final Clock clock;

    public SignalExecutionServiceImpl(
            OrderPlacementClient orders,
            LedgerBalancesClient balances,
            PairRulesClient pairRules,
            SignalMapper signals,
            StrategyInstanceMapper instances,
            ObjectProvider<Clock> clock) {
        this.orders = orders;
        this.balances = balances;
        this.pairRules = pairRules;
        this.signals = signals;
        this.instances = instances;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public void execute(StrategySignal signal) {
        String side = signal.getSide();
        String type = signal.getOrderType();
        if (side == null || type == null) {
            return;
        }
        StrategyInstance instance = instances.selectById(signal.getInstanceId());
        if (instance == null || instance.getStatus() != StrategyStatus.RUNNING) {
            // Paused (or deleted) after the signal was decided: its orders are being canceled (P7-T08).
            log.info(
                    "Signal {}: strategy instance {} is not running, no order placed",
                    signal.getSignalId(),
                    signal.getInstanceId());
            record(signal, null, SKIPPED);
            return;
        }
        BigDecimal qty = signal.getQty();
        if ("SELL".equals(side) && qty != null) {
            qty = sellable(signal, qty);
            if (qty == null) {
                record(signal, null, SKIPPED);
                return;
            }
        }
        SystemOrderRequest request = new SystemOrderRequest(
                signal.getUserId(),
                UUID.fromString(signal.getSignalId()),
                "STRATEGY",
                signal.getSymbol(),
                side,
                type,
                "LIMIT".equals(type) ? "GTC" : "IOC",
                qty == null ? null : qty.stripTrailingZeros(),
                strip(signal.getNotional()),
                strip(signal.getLimitPrice()));
        SystemOrderResponse order;
        try {
            order = orders.place(request);
        } catch (HttpClientErrorException e) {
            // A request order refuses (validation): sending it again cannot help.
            log.error(
                    "Signal {} of strategy instance {}: order refused the request: {}",
                    signal.getSignalId(),
                    signal.getInstanceId(),
                    e.getResponseBodyAsString());
            record(signal, null, INVALID);
            return;
        }
        record(signal, order.orderId(), order.status());
        log.info(
                "Signal {} of strategy instance {}: order {} {}{}",
                signal.getSignalId(),
                signal.getInstanceId(),
                order.orderId(),
                order.status(),
                order.rejectReason() == null ? "" : " (" + order.rejectReason() + ")");
    }

    @Override
    public void track(OrderEvent event) {
        String key = event.getIdempotencyKey();
        if (!"STRATEGY".equals(event.getSource()) || key == null) {
            return;
        }
        signals.recordOrder(key, event.getOrderId(), event.getStatus(), clock.instant(), ACTOR);
    }

    @Override
    public int cancelOrdersOfInactiveInstances(int limit) {
        List<Signal> open = signals.selectOpenOfInactive(limit);
        int asked = 0;
        for (Signal signal : open) {
            String id = Objects.requireNonNull(signal.getId());
            long orderId = Objects.requireNonNull(signal.getOrderId());
            SystemOrderResponse order;
            try {
                order = orders.cancel(Objects.requireNonNull(signal.getUserId()), orderId);
            } catch (HttpClientErrorException.TooManyRequests e) {
                log.info("No token of the user's bucket to cancel order {}; next round", orderId);
                break;
            } catch (RestClientException e) {
                log.warn("Cancel of order {} of signal {} failed; next round: {}", orderId, id, e.toString());
                continue;
            }
            asked++;
            signals.recordOrder(id, orderId, order.status(), clock.instant(), ACTOR);
            log.info(
                    "Order {} of paused strategy instance {} (signal {}): {}",
                    orderId,
                    signal.getInstanceId(),
                    id,
                    order.status());
        }
        return asked;
    }

    /** The quantity to sell, capped by the available balance; null when it is below the pair's minimum. */
    private @Nullable BigDecimal sellable(StrategySignal signal, BigDecimal wanted) {
        String symbol = signal.getSymbol();
        Optional<PairRules> rules = pairRules.find(symbol);
        if (rules.isEmpty()) {
            log.warn("Signal {}: {} is not tradable, the sell is skipped", signal.getSignalId(), symbol);
            return null;
        }
        String base = symbol.substring(0, symbol.indexOf('/'));
        BigDecimal available = balances.available(signal.getUserId(), base);
        BigDecimal capped =
                Decimals.roundDown(wanted.min(available), rules.get().qtyIncrement());
        if (Decimals.lt(capped, rules.get().minOrderSize()) || !Decimals.isPositive(capped)) {
            log.warn(
                    "Signal {}: selling {} {} (wanted {}, available {}) is below the minimum order size {}, skipped",
                    signal.getSignalId(),
                    capped.toPlainString(),
                    base,
                    wanted.toPlainString(),
                    available.toPlainString(),
                    rules.get().minOrderSize().toPlainString());
            return null;
        }
        if (Decimals.lt(capped, wanted)) {
            log.info(
                    "Signal {}: sell capped at the available {} {} (wanted {})",
                    signal.getSignalId(),
                    capped.toPlainString(),
                    base,
                    wanted.toPlainString());
        }
        return capped;
    }

    private void record(StrategySignal signal, @Nullable Long orderId, String status) {
        signals.recordOrder(Objects.requireNonNull(signal.getSignalId()), orderId, status, clock.instant(), ACTOR);
    }

    private static @Nullable BigDecimal strip(@Nullable BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros();
    }
}
