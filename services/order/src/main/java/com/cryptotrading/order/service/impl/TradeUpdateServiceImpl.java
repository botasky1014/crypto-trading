package com.cryptotrading.order.service.impl;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.TradeUpdateService;
import com.cryptotrading.order.statemachine.OrderEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class TradeUpdateServiceImpl implements TradeUpdateService {

    private static final Logger log = LoggerFactory.getLogger(TradeUpdateServiceImpl.class);

    static final String SPAN = "order trade update";

    private final TradeUpdateRecords records;
    private final OrderMetrics metrics;
    private final OrderMapper orders;
    private final TraceContinuation traces;

    TradeUpdateServiceImpl(
            TradeUpdateRecords records, OrderMetrics metrics, OrderMapper orders, TraceContinuation traces) {
        this.records = records;
        this.metrics = metrics;
        this.orders = orders;
        this.traces = traces;
    }

    @Override
    public TradeUpdateOutcome handle(TradeUpdate update) {
        TradeUpdateOutcome outcome;
        try {
            outcome = classifyAndApply(update);
        } catch (RuntimeException e) {
            log.error("Trade update {} could not be applied: {}", update.eventName(), update.raw(), e);
            outcome = TradeUpdateOutcome.FAILED;
        }
        metrics.tradeUpdate(update.eventName(), outcome);
        return outcome;
    }

    private TradeUpdateOutcome classifyAndApply(TradeUpdate update) {
        var reported = update.order();
        if (reported == null) {
            log.warn("Trade update {} without a readable order: {}", update.eventName(), update.raw());
            return TradeUpdateOutcome.FAILED;
        }
        Long orderId = orderId(reported.clientOrderId());
        if (orderId == null) {
            log.warn(
                    "Trade update {} of order {} (client_order_id {}) is not from this platform; dropped",
                    update.eventName(),
                    reported.id(),
                    reported.clientOrderId());
            return TradeUpdateOutcome.FOREIGN;
        }
        OrderEvent event = event(update);
        if (event == null) {
            log.debug("Trade update {} of order {} needs no action", update.eventName(), orderId);
            return TradeUpdateOutcome.IGNORED;
        }
        // The stream message carries no trace context: continue the trace of the order's placing request (P8-T02),
        // so the fill and its settlement in ledger (order.events) are in the same trace.
        return traces.inSpan(
                SPAN,
                orders.selectTraceParent(orderId),
                () -> LogFields.withOrderId(orderId, () -> {
                    TradeUpdateOutcome outcome = records.apply(orderId, event, update);
                    log.info("Order {}: trade update {} {}", orderId, update.eventName(), outcome);
                    return outcome;
                }));
    }

    /** The local order id of a {@code ct-<id>} client_order_id, or null for anything else. */
    static @Nullable Long orderId(@Nullable String clientOrderId) {
        if (clientOrderId == null || !clientOrderId.startsWith(Order.CLIENT_ORDER_ID_PREFIX)) {
            return null;
        }
        try {
            return Long.parseLong(clientOrderId.substring(Order.CLIENT_ORDER_ID_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The state machine event of a trade update type, or null for the types that change nothing locally:
     * {@code pending_new} / {@code accepted} (not yet routed; {@code new} follows), {@code pending_cancel} (the
     * cancel request is tracked by the cancel endpoint), {@code done_for_day}, {@code replaced} and the other
     * equities-only types, and unrecognized ones.
     */
    private static @Nullable OrderEvent event(TradeUpdate update) {
        return switch (update.event()) {
            case NEW -> OrderEvent.ACCEPT;
            case PARTIAL_FILL -> OrderEvent.PARTIAL_FILL;
            case FILL -> OrderEvent.FILL;
            case CANCELED -> OrderEvent.CANCEL;
            case EXPIRED -> OrderEvent.EXPIRE;
            case REJECTED -> OrderEvent.REJECT;
            default -> null;
        };
    }
}
