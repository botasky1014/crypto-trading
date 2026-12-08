package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaException;
import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.order.client.LedgerClient;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.RejectReason;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.RecoveryService;
import com.cryptotrading.order.service.SubmitService;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * UNKNOWN recovery (design.md 5.3.4), the open orders poll (5.3.5) and stuck NEW orders (P5-T03 leftover). Every
 * Alpaca query takes a SYSTEM_QUERY token first; without one the round ends and the rest waits for the next round.
 * An UNKNOWN order is never submitted a second time unless Alpaca answered 404 for its client_order_id.
 */
@Service
class RecoveryServiceImpl implements RecoveryService {

    static final String JOB_UNKNOWN = "unknown";
    static final String JOB_POLL = "poll";
    static final String JOB_STUCK_NEW = "stuck_new";

    private static final List<OrderStatus> OPEN =
            List.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED, OrderStatus.CANCEL_REQUESTED);

    /** Alpaca statuses of an order that a cancel has not reached (pending_cancel has, final ones are done). */
    private static final Set<com.cryptotrading.alpaca.model.trading.OrderStatus> STILL_OPEN = EnumSet.of(
            com.cryptotrading.alpaca.model.trading.OrderStatus.PENDING_NEW,
            com.cryptotrading.alpaca.model.trading.OrderStatus.NEW,
            com.cryptotrading.alpaca.model.trading.OrderStatus.ACCEPTED,
            com.cryptotrading.alpaca.model.trading.OrderStatus.ACCEPTED_FOR_BIDDING,
            com.cryptotrading.alpaca.model.trading.OrderStatus.PARTIALLY_FILLED,
            com.cryptotrading.alpaca.model.trading.OrderStatus.HELD);

    private static final Logger log = LoggerFactory.getLogger(RecoveryServiceImpl.class);

    private final OrderMapper orders;
    private final TradeUpdateRecords snapshots;
    private final OrderRecords orderRecords;
    private final SubmitService submitService;
    private final CancelService cancels;
    private final AlpacaTradingApi alpaca;
    private final AlpacaRateLimiter rateLimiter;
    private final LedgerClient ledger;
    private final OrderProperties properties;
    private final OrderMetrics metrics;
    private final Clock clock;

    /** Last order id of the previous poll page; 0 starts from the beginning. */
    private final AtomicLong pollCursor = new AtomicLong();

    RecoveryServiceImpl(
            OrderMapper orders,
            TradeUpdateRecords snapshots,
            OrderRecords orderRecords,
            SubmitService submitService,
            CancelService cancels,
            AlpacaTradingApi alpaca,
            AlpacaRateLimiter rateLimiter,
            LedgerClient ledger,
            OrderProperties properties,
            OrderMetrics metrics,
            ObjectProvider<Clock> clock) {
        this.orders = orders;
        this.snapshots = snapshots;
        this.orderRecords = orderRecords;
        this.submitService = submitService;
        this.cancels = cancels;
        this.alpaca = alpaca;
        this.rateLimiter = rateLimiter;
        this.ledger = ledger;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public int recoverUnknown() {
        OrderProperties.Recovery settings = properties.getRecovery();
        List<Order> due = unchangedFor(List.of(OrderStatus.UNKNOWN), settings.getUnknownAfter(), 0);
        int handled = 0;
        for (Order order : due) {
            if (!token(JOB_UNKNOWN)) {
                break;
            }
            handled++;
            long orderId = Objects.requireNonNull(order.getId());
            String clientOrderId = Objects.requireNonNull(order.getClientOrderId());
            try {
                var reported = alpaca.getOrderByClientOrderId(clientOrderId);
                // AUDIT: ORDER_RECOVER
                TradeUpdateOutcome outcome = snapshots.applySnapshot(orderId, reported);
                log.info("UNKNOWN order {} found at Alpaca ({}): {}", orderId, reported.status(), outcome);
                metrics.recovery(JOB_UNKNOWN, "found_" + outcome.name().toLowerCase(Locale.ROOT));
            } catch (AlpacaNotFoundException e) {
                log.info("UNKNOWN order {} ({}) is not at Alpaca; resubmitting", orderId, clientOrderId);
                boolean sent = submitService.resubmit(orderId);
                metrics.recovery(JOB_UNKNOWN, sent ? "resubmitted" : "not_resubmitted");
            } catch (AlpacaException e) {
                log.warn("UNKNOWN order {}: Alpaca query failed, next round: {}", orderId, e.toString());
                metrics.recovery(JOB_UNKNOWN, "query_failed");
            } catch (RuntimeException e) {
                log.error("Recovering UNKNOWN order {} failed", orderId, e);
                metrics.recovery(JOB_UNKNOWN, "failed");
            }
        }
        return handled;
    }

    @Override
    public int pollOpenOrders() {
        OrderProperties.Recovery settings = properties.getRecovery();
        List<Order> page = unchangedFor(OPEN, settings.getPollQuiet(), pollCursor.get());
        // A short page is the end: the next poll starts from the first order again.
        pollCursor.set(
                page.size() < settings.getBatchSize()
                        ? 0
                        : Objects.requireNonNull(page.getLast().getId()));
        int handled = 0;
        for (Order order : page) {
            if (!token(JOB_POLL)) {
                // Not polled this time: the next poll continues here.
                pollCursor.set(Objects.requireNonNull(order.getId()) - 1);
                break;
            }
            handled++;
            long orderId = Objects.requireNonNull(order.getId());
            try {
                var reported = alpaca.getOrderByClientOrderId(Objects.requireNonNull(order.getClientOrderId()));
                TradeUpdateOutcome outcome = snapshots.applySnapshot(orderId, reported);
                if (outcome == TradeUpdateOutcome.APPLIED) {
                    log.info("Open order {} caught up with Alpaca ({})", orderId, reported.status());
                }
                metrics.recovery(JOB_POLL, outcome.name().toLowerCase(Locale.ROOT));
                // A cancel Alpaca did not get (P5-T08): CANCEL_REQUESTED here, still open there.
                if (order.getStatus() == OrderStatus.CANCEL_REQUESTED && STILL_OPEN.contains(reported.status())) {
                    boolean sent = cancels.resend(order);
                    metrics.recovery(JOB_POLL, sent ? "cancel_resent" : "cancel_not_resent");
                }
            } catch (AlpacaNotFoundException e) {
                log.error("Open order {} ({}) is not at Alpaca", orderId, order.getClientOrderId());
                metrics.recovery(JOB_POLL, "not_found");
            } catch (AlpacaException e) {
                log.warn("Open order {}: Alpaca query failed, next poll: {}", orderId, e.toString());
                metrics.recovery(JOB_POLL, "query_failed");
            } catch (RuntimeException e) {
                log.error("Polling open order {} failed", orderId, e);
                metrics.recovery(JOB_POLL, "failed");
            }
        }
        return handled;
    }

    @Override
    public int releaseStuckNew() {
        List<Order> stuck =
                unchangedFor(List.of(OrderStatus.NEW), properties.getRecovery().getStuckNewAfter(), 0);
        int rejected = 0;
        for (Order order : stuck) {
            long orderId = Objects.requireNonNull(order.getId());
            try {
                if (!ledger.release(orderId)) {
                    log.warn("Stuck NEW order {}: the freeze could not be released yet", orderId);
                    metrics.recovery(JOB_STUCK_NEW, "release_failed");
                    continue;
                }
                String reason = RejectReason.LEDGER_UNAVAILABLE.name();
                // AUDIT: ORDER_RECOVER
                if (orderRecords.rejectLocally(order, reason)) {
                    log.info("Stuck NEW order {} released and rejected ({})", orderId, reason);
                    metrics.orderRejected(reason);
                    metrics.recovery(JOB_STUCK_NEW, "rejected");
                    rejected++;
                }
            } catch (RuntimeException e) {
                log.error("Releasing stuck NEW order {} failed", orderId, e);
                metrics.recovery(JOB_STUCK_NEW, "failed");
            }
        }
        return rejected;
    }

    @Override
    public void refreshGauges() {
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (Map<String, Object> row : orders.countGroupByStatus()) {
            counts.put(
                    OrderStatus.valueOf(Objects.toString(row.get("status"))),
                    ((Number) Objects.requireNonNull(row.get("orders"))).longValue());
        }
        metrics.orderStatuses(counts);
    }

    private List<Order> unchangedFor(List<OrderStatus> statuses, Duration quiet, long afterId) {
        return orders.selectUnchangedSince(
                statuses,
                clock.instant().minus(quiet),
                afterId,
                properties.getRecovery().getBatchSize());
    }

    private boolean token(String job) {
        RateLimitDecision token = rateLimiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY);
        if (!token.allowed()) {
            log.info("No Alpaca token for {} recovery ({}); rest in the next round", job, token.rejectedBy());
            metrics.recovery(job, "no_token");
            return false;
        }
        return true;
    }
}
