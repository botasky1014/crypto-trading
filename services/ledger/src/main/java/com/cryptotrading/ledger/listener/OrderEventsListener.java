package com.cryptotrading.ledger.listener;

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
        settlement.apply(update);
    }
}
