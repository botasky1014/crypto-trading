package com.cryptotrading.ledger.listener;

import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.ledger.model.dto.OrderUpdate;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.OrderSettlementService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * order.events (P5-T05): fills and final states change balances; OrderAccepted is skipped before touching the
 * database. Consumer group {@code ledger} (common-kafka default); failures are retried and then go to the DLT (e.g.
 * a fill the user cannot pay, design.md 5.4.4).
 */
@Component
public class OrderEventsListener {

    static final String AUDIT_ACTOR = AuditContext.SYSTEM_PREFIX + "ledger-order-events";

    private final OrderSettlementService settlement;

    public OrderEventsListener(OrderSettlementService settlement) {
        this.settlement = settlement;
    }

    @KafkaListener(topics = Topics.ORDER_EVENTS)
    public void onOrderEvent(OrderEvent event) {
        OrderUpdate update = new OrderUpdate(
                event.getEventId(),
                event.getEventType(),
                event.getOrderId(),
                event.getUserId(),
                event.getSymbol(),
                TradeSide.valueOf(event.getSide()),
                event.getStatus(),
                event.getFilledQty(),
                event.getFillQty(),
                event.getFillPrice());
        if (!OrderUpdate.FILLED_EVENT.equals(update.eventType()) && !update.isFinal()) {
            return;
        }
        // FUNDS_RELEASE records of final orders name this listener as their actor (P6-T04). The log lines of the
        // settlement carry the order and its user (P8-T03).
        try (var order = LogFields.orderId(event.getOrderId());
                var user = LogFields.userId(event.getUserId())) {
            AuditContext.runAsSystem(AUDIT_ACTOR, () -> settlement.apply(update));
        }
    }
}
