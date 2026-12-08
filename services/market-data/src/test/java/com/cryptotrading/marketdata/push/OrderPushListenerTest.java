package com.cryptotrading.marketdata.push;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.order.OrderEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class OrderPushListenerTest {

    static final Instant TIME = Instant.parse("2026-12-08T01:02:03.456789Z");

    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final OrderPushListener listener =
            new OrderPushListener(redis, new PushFrames(JsonMapper.builder().build()));

    static OrderEvent.Builder event(String eventType, String status) {
        return OrderEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType(eventType)
                .setOccurredAt(TIME)
                .setProducer("order")
                .setOrderId(42)
                .setClientOrderId("ct-42")
                .setUserId("u-1")
                .setSymbol("BTC/USD")
                .setSide("BUY")
                .setType("LIMIT")
                .setTif("GTC")
                .setSource("MANUAL")
                .setStatus(status)
                .setQty(scaled("0.002"))
                .setLimitPrice(scaled("97000"))
                .setFilledQty(scaled("0"));
    }

    static BigDecimal scaled(String value) {
        return new BigDecimal(value).setScale(18);
    }

    static ConsumerRecord<String, Object> record(Object value) {
        return new ConsumerRecord<>(Topics.ORDER_EVENTS, 0, 0, "u-1", value);
    }

    @Test
    void aFillGoesToTheUsersChannelAsUserOrders() {
        listener.onEvent(record(event("OrderFilled", "PARTIALLY_FILLED")
                .setFilledQty(scaled("0.0010"))
                .setAvgFillPrice(scaled("96999.5"))
                .setFillQty(scaled("0.001"))
                .setFillPrice(scaled("96999.50"))
                .build()));

        verify(redis)
                .convertAndSend(
                        "push:user:u-1",
                        "{\"ch\":\"user:orders\",\"data\":{\"orderId\":42,\"symbol\":\"BTC/USD\",\"side\":\"BUY\","
                                + "\"type\":\"LIMIT\",\"eventType\":\"OrderFilled\",\"status\":\"PARTIALLY_FILLED\","
                                + "\"filledQty\":\"0.001\",\"avgFillPrice\":\"96999.5\",\"fillQty\":\"0.001\","
                                + "\"fillPrice\":\"96999.5\",\"rejectReason\":null,\"ts\":" + TIME.toEpochMilli()
                                + "}}");
    }

    @Test
    void aRejectionCarriesItsReason() {
        listener.onEvent(record(
                event("OrderRejected", "REJECTED").setRejectReason("ALPACA_403").build()));

        verify(redis)
                .convertAndSend(
                        "push:user:u-1",
                        "{\"ch\":\"user:orders\",\"data\":{\"orderId\":42,\"symbol\":\"BTC/USD\",\"side\":\"BUY\","
                                + "\"type\":\"LIMIT\",\"eventType\":\"OrderRejected\",\"status\":\"REJECTED\","
                                + "\"filledQty\":\"0\",\"avgFillPrice\":null,\"fillQty\":null,\"fillPrice\":null,"
                                + "\"rejectReason\":\"ALPACA_403\",\"ts\":" + TIME.toEpochMilli() + "}}");
    }

    @Test
    void otherRecordsAreNotPushed() {
        listener.onEvent(record("something else"));

        verify(redis, never()).convertAndSend(anyString(), anyString());
    }
}
