package com.cryptotrading.ledger.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.ledger.model.dto.OrderUpdate;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.OrderSettlementService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OrderEventsListenerTest {

    final OrderSettlementService settlement = mock(OrderSettlementService.class);
    final OrderEventsListener listener = new OrderEventsListener(settlement);

    @Test
    void acceptedOrdersAreSkipped() {
        listener.onOrderEvent(event("OrderAccepted", "ACCEPTED", null, null));

        then(settlement).should(never()).apply(any());
    }

    @Test
    void fillsArePassedOnWithThisFillsAmounts() {
        OrderEvent event = event("OrderFilled", "PARTIALLY_FILLED", "0.001", "50000");

        listener.onOrderEvent(event);

        ArgumentCaptor<OrderUpdate> update = ArgumentCaptor.forClass(OrderUpdate.class);
        then(settlement).should().apply(update.capture());
        assertThat(update.getValue())
                .isEqualTo(new OrderUpdate(
                        event.getEventId(),
                        "OrderFilled",
                        7,
                        "user-1",
                        "BTC/USD",
                        TradeSide.SELL,
                        "PARTIALLY_FILLED",
                        BigDecimal.ZERO,
                        new BigDecimal("0.001"),
                        new BigDecimal("50000")));
    }

    @Test
    void finalStatesArePassedOn() {
        listener.onOrderEvent(event("OrderRejected", "REJECTED", null, null));

        then(settlement).should().apply(any());
    }

    private static OrderEvent event(
            String type,
            String status,
            @org.jspecify.annotations.Nullable String fillQty,
            @org.jspecify.annotations.Nullable String fillPrice) {
        return OrderEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType(type)
                .setOccurredAt(Instant.now())
                .setProducer("order")
                .setOrderId(7)
                .setClientOrderId("ct-7")
                .setUserId("user-1")
                .setSymbol("BTC/USD")
                .setSide("SELL")
                .setType("MARKET")
                .setTif("GTC")
                .setSource("MANUAL")
                .setStatus(status)
                .setQty(new BigDecimal("0.002"))
                .setNotional(null)
                .setLimitPrice(null)
                .setAlpacaOrderId(null)
                .setFilledQty(BigDecimal.ZERO)
                .setAvgFillPrice(null)
                .setFillQty(fillQty == null ? null : new BigDecimal(fillQty))
                .setFillPrice(fillPrice == null ? null : new BigDecimal(fillPrice))
                .setRejectReason(null)
                .build();
    }
}
