package com.cryptotrading.order.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.events.testing.EventJson;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderEventType;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.impl.ContractEventPublisher;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.avro.specific.SpecificRecordBase;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.contract.verifier.converter.YamlContract;
import org.springframework.cloud.contract.verifier.messaging.MessageVerifierReceiver;
import org.springframework.cloud.contract.verifier.messaging.MessageVerifierSender;
import org.springframework.cloud.contract.verifier.messaging.internal.ContractVerifierMessage;
import org.springframework.cloud.contract.verifier.messaging.internal.ContractVerifierMessaging;
import org.springframework.cloud.contract.verifier.messaging.internal.ContractVerifierObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Producer side of the order.events contracts with ledger (contracts/ledger, P5-T10). Each trigger builds an order as
 * it stands after a status change and passes it to the real {@code OrderEventPublisher}; the record written to the
 * (mocked) outbox is checked as its JSON view ({@link EventJson}), with the Kafka key in header {@code key}. Kafka and
 * Apicurio are not involved: their side is covered by common-kafka's tests and the Schema compatibility check.
 */
@SpringJUnitConfig(LedgerBase.MessagingConfig.class)
public abstract class LedgerBase {

    static final Instant NOW = Instant.parse("2026-12-08T10:00:01Z");

    @Autowired
    private Outbox outbox;

    private ContractEventPublisher publisher;

    @BeforeEach
    void setUpPublisher() {
        outbox.messages.clear();
        publisher = new ContractEventPublisher(outbox.mock, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    public void orderPartiallyFilled() {
        Order order = limitBuy(1001, OrderStatus.PARTIALLY_FILLED, "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f");
        order.setFilledQty(new BigDecimal("0.0004"));
        order.setAvgFillPrice(new BigDecimal("44990.5"));
        publisher.publishFill(order, new BigDecimal("0.0004"), new BigDecimal("44990.5"));
    }

    public void orderFilled() {
        Order order = order(1002, OrderStatus.FILLED, "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e52");
        order.setSide(OrderSide.SELL);
        order.setType(OrderType.MARKET);
        order.setTif(TimeInForce.IOC);
        order.setQty(new BigDecimal("0.002"));
        order.setFilledQty(new BigDecimal("0.002"));
        order.setAvgFillPrice(new BigDecimal("45010"));
        publisher.publishFill(order, new BigDecimal("0.002"), new BigDecimal("45010"));
    }

    public void orderCanceled() {
        Order order = limitBuy(1003, OrderStatus.CANCELED, "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e53");
        order.setFilledQty(new BigDecimal("0.0004"));
        order.setAvgFillPrice(new BigDecimal("44990.5"));
        publisher.publish(order, OrderEventType.CANCELED);
    }

    public void orderRejected() {
        Order order = limitBuy(1004, OrderStatus.REJECTED, null);
        order.setRejectReason("ALPACA_403");
        publisher.publish(order, OrderEventType.REJECTED);
    }

    public void orderAccepted() {
        publisher.publish(
                limitBuy(1005, OrderStatus.ACCEPTED, "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e55"), OrderEventType.ACCEPTED);
    }

    private static Order limitBuy(long id, OrderStatus status, @Nullable String alpacaOrderId) {
        Order order = order(id, status, alpacaOrderId);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("45000"));
        return order;
    }

    private static Order order(long id, OrderStatus status, @Nullable String alpacaOrderId) {
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId("ct-" + id);
        order.setUserId("user-1");
        order.setSymbol("BTC/USD");
        order.setSource(OrderSource.MANUAL);
        order.setSide(OrderSide.BUY);
        order.setType(OrderType.LIMIT);
        order.setTif(TimeInForce.GTC);
        order.setStatus(status);
        order.setFilledQty(BigDecimal.ZERO);
        order.setAlpacaOrderId(alpacaOrderId);
        return order;
    }

    /** A mocked outbox that keeps what was published, per topic. */
    static final class Outbox {

        final EventOutbox mock = mock(EventOutbox.class);
        final BlockingQueue<ContractVerifierMessage> messages = new LinkedBlockingQueue<>();

        Outbox() {
            willAnswer(call -> {
                        String topic = call.getArgument(0);
                        String key = call.getArgument(1);
                        SpecificRecordBase event = call.getArgument(2);
                        messages.add(new ContractVerifierMessage(
                                EventJson.toJson(event), Map.of("key", key, "topic", topic)));
                        return null;
                    })
                    .given(mock)
                    .publish(anyString(), anyString(), any());
        }

        @Nullable
        ContractVerifierMessage take(String topic, long timeout, TimeUnit unit) throws InterruptedException {
            ContractVerifierMessage message = messages.poll(timeout, unit);
            if (message != null && !topic.equals(message.getHeader("topic"))) {
                throw new AssertionError("Message for " + message.getHeader("topic") + ", expected " + topic);
            }
            return message;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MessagingConfig {

        @Bean
        Outbox outbox() {
            return new Outbox();
        }

        @Bean
        ContractVerifierObjectMapper contractVerifierObjectMapper() {
            return new ContractVerifierObjectMapper();
        }

        @Bean
        ContractVerifierMessaging<ContractVerifierMessage> contractVerifierMessaging(Outbox outbox) {
            MessageVerifierReceiver<ContractVerifierMessage> receiver = new MessageVerifierReceiver<>() {
                @Override
                public @Nullable ContractVerifierMessage receive(
                        String destination, long timeout, TimeUnit unit, @Nullable YamlContract contract) {
                    try {
                        return outbox.take(destination, timeout, unit);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }

                @Override
                public @Nullable ContractVerifierMessage receive(String destination, @Nullable YamlContract contract) {
                    return receive(destination, 1, TimeUnit.SECONDS, contract);
                }
            };
            MessageVerifierSender<ContractVerifierMessage> sender = new MessageVerifierSender<>() {
                @Override
                public void send(ContractVerifierMessage message, String destination, @Nullable YamlContract contract) {
                    throw new UnsupportedOperationException("order only produces order.events");
                }

                @Override
                public <T> void send(
                        T payload, Map<String, Object> headers, String destination, @Nullable YamlContract contract) {
                    throw new UnsupportedOperationException("order only produces order.events");
                }
            };
            return new ContractVerifierMessaging<>(sender, receiver) {
                @Override
                protected ContractVerifierMessage convert(ContractVerifierMessage message) {
                    return message;
                }
            };
        }
    }
}
