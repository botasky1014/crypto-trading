package com.cryptotrading.ledger.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.events.testing.EventJson;
import com.cryptotrading.ledger.model.dto.OrderUpdate;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.OrderSettlementService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.cloud.contract.verifier.converter.YamlContract;
import org.springframework.cloud.contract.verifier.messaging.MessageVerifierSender;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumer side of order's order.events contracts (P5-T10): each message of order's stubs is rebuilt into the Avro
 * record from its JSON view ({@link EventJson}) and handed to the real {@link OrderEventsListener}; the settlement it
 * asks for is checked. A field order stops sending, renames or formats differently fails here or in order's
 * producer test.
 */
class OrderEventsContractTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static final OrderSettlementService settlement = mock(OrderSettlementService.class);
    static final OrderEventsListener listener = new OrderEventsListener(settlement);

    @RegisterExtension
    static final StubRunnerExtension stubs = new StubRunnerExtension()
            .downloadStub("com.cryptotrading", "order")
            .stubsMode(StubsMode.CLASSPATH)
            .messageVerifierSender(new ListenerSender());

    @BeforeEach
    void resetSettlement() {
        reset(settlement);
    }

    @Test
    void aPartialFillIsSettled() {
        stubs.trigger("order_partially_filled");

        OrderUpdate update = settled();
        assertThat(update.eventId()).isEqualTo(UUID.fromString("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a51"));
        assertThat(update.eventType()).isEqualTo("OrderFilled");
        assertThat(update.orderId()).isEqualTo(1001);
        assertThat(update.userId()).isEqualTo("user-1");
        assertThat(update.symbol()).isEqualTo("BTC/USD");
        assertThat(update.side()).isEqualTo(TradeSide.BUY);
        assertThat(update.isFinal()).isFalse();
        assertThat(update.filledQty()).isEqualByComparingTo("0.0004");
        assertThat(update.fillQty()).isEqualByComparingTo("0.0004");
        assertThat(update.fillPrice()).isEqualByComparingTo("44990.5");
    }

    @Test
    void aFullFillIsSettledAndFinal() {
        stubs.trigger("order_filled");

        OrderUpdate update = settled();
        assertThat(update.side()).isEqualTo(TradeSide.SELL);
        assertThat(update.isFinal()).isTrue();
        assertThat(update.filledQty()).isEqualByComparingTo("0.002");
        assertThat(update.fillQty()).isEqualByComparingTo("0.002");
        assertThat(update.fillPrice()).isEqualByComparingTo("45010");
    }

    @Test
    void aCancelReleasesTheRest() {
        stubs.trigger("order_canceled");

        OrderUpdate update = settled();
        assertThat(update.eventType()).isEqualTo("OrderCanceled");
        assertThat(update.isFinal()).isTrue();
        assertThat(update.filledQty()).isEqualByComparingTo("0.0004");
        assertThat(update.fillQty()).isNull();
    }

    @Test
    void aRejectionReleasesEverything() {
        stubs.trigger("order_rejected");

        OrderUpdate update = settled();
        assertThat(update.eventType()).isEqualTo("OrderRejected");
        assertThat(update.isFinal()).isTrue();
        assertThat(update.filledQty()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void anAcceptanceChangesNothing() {
        stubs.trigger("order_accepted");

        then(settlement).shouldHaveNoInteractions();
    }

    @Test
    void everyMessageOfTheStubsIsCovered() {
        assertThat(stubs.labels().values().stream().flatMap(labels -> labels.stream()))
                .containsExactlyInAnyOrder(
                        "order_partially_filled", "order_filled", "order_canceled", "order_rejected", "order_accepted");
    }

    private static OrderUpdate settled() {
        ArgumentCaptor<OrderUpdate> update = ArgumentCaptor.forClass(OrderUpdate.class);
        then(settlement).should().apply(update.capture());
        return update.getValue();
    }

    /** Delivers a stub message to the listener as the Kafka consumer would: the Avro record. */
    static final class ListenerSender implements MessageVerifierSender<Object> {

        @Override
        public void send(Object message, String destination, @Nullable YamlContract contract) {
            send(message, Map.of(), destination, contract);
        }

        @Override
        public <T> void send(
                T payload, Map<String, Object> headers, String destination, @Nullable YamlContract contract) {
            assertThat(destination).isEqualTo(Topics.ORDER_EVENTS);
            listener.onOrderEvent(EventJson.fromJson(json(payload), OrderEvent.class));
        }

        private static Map<String, Object> json(Object payload) {
            String text = payload instanceof byte[] bytes
                    ? new String(bytes, StandardCharsets.UTF_8)
                    : payload instanceof String string ? string : JSON.writeValueAsString(payload);
            return JSON.readValue(text, new TypeReference<Map<String, Object>>() {});
        }
    }
}
