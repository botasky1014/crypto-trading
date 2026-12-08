package com.cryptotrading.events.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.events.order.OrderEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventJsonTest {

    static final BigDecimal ZERO = BigDecimal.ZERO.setScale(18);

    static OrderEvent filled() {
        return OrderEvent.newBuilder()
                .setEventId(UUID.fromString("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a5b"))
                .setEventType("OrderFilled")
                .setOccurredAt(Instant.parse("2026-12-08T10:00:01.123456Z"))
                .setProducer("order")
                .setOrderId(1001)
                .setClientOrderId("ct-1001")
                .setUserId("user-1")
                .setSymbol("BTC/USD")
                .setSide("BUY")
                .setType("LIMIT")
                .setTif("GTC")
                .setSource("MANUAL")
                .setStatus("PARTIALLY_FILLED")
                .setQty(new BigDecimal("0.001").setScale(18))
                .setLimitPrice(new BigDecimal("45000").setScale(18))
                .setFilledQty(new BigDecimal("0.0004").setScale(18))
                .setFillQty(new BigDecimal("0.0004").setScale(18))
                .setFillPrice(new BigDecimal("44990.5").setScale(18))
                .build();
    }

    @Test
    void decimalsAreTrimmedStringsAndNullsAreLeftOut() {
        Map<String, Object> json = EventJson.toJson(filled());

        assertThat(json)
                .containsEntry("eventId", "3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a5b")
                .containsEntry("occurredAt", "2026-12-08T10:00:01.123456Z")
                .containsEntry("orderId", 1001L)
                .containsEntry("qty", "0.001")
                .containsEntry("limitPrice", "45000")
                .containsEntry("fillPrice", "44990.5")
                .doesNotContainKeys("notional", "avgFillPrice", "alpacaOrderId", "rejectReason");
        assertThat(EventJson.toJson(
                        OrderEvent.newBuilder(filled()).setFilledQty(ZERO).build()))
                .containsEntry("filledQty", "0");
    }

    @Test
    void theViewRebuildsTheSameRecord() {
        OrderEvent event = filled();

        assertThat(EventJson.fromJson(EventJson.toJson(event), OrderEvent.class))
                .isEqualTo(event);
        // JSON parsers give small numbers as Integer.
        Map<String, Object> json = new java.util.HashMap<>(EventJson.toJson(event));
        json.put("orderId", 1001);
        assertThat(EventJson.fromJson(json, OrderEvent.class).getOrderId()).isEqualTo(1001L);
    }

    @Test
    void unknownFieldsAreRefused() {
        Map<String, Object> json = new java.util.HashMap<>(EventJson.toJson(filled()));
        json.put("fee", "1");

        assertThatThrownBy(() -> EventJson.fromJson(json, OrderEvent.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fee");
    }
}
