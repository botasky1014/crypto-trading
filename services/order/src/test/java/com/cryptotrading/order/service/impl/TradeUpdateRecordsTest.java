package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.order.mapper.OrderFillMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.entity.OrderFill;
import com.cryptotrading.order.model.enums.OrderEventType;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStateMachine;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.cryptotrading.order.statemachine.TransitionGuard;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Snapshot application and the recovered fill (P5-T07, decided 2026-12-08: the difference as one fill), with the
 * status service standing in for the guarded updates; the SQL is covered by the integration tests.
 */
class TradeUpdateRecordsTest {

    static final long ID = 7;

    final OrderMapper orders = mock(OrderMapper.class);
    final OrderFillMapper fills = mock(OrderFillMapper.class);
    final OrderStatusService status = mock(OrderStatusService.class);
    final OrderEventPublisher events = mock(OrderEventPublisher.class);
    final TradeUpdateRecords records;

    TradeUpdateRecordsTest() {
        @SuppressWarnings("unchecked")
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        given(clock.getIfAvailable(any()))
                .willReturn(Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC));
        records = new TradeUpdateRecords(
                orders, fills, status, events, new OrderMetrics(new SimpleMeterRegistry()), clock);
    }

    @BeforeEach
    void setUp() {
        // The guarded updates, as far as the order in memory goes.
        given(status.apply(any(), any(), any())).willAnswer(call -> {
            Order order = call.getArgument(0);
            OrderEvent event = call.getArgument(1);
            StatusChange change = call.getArgument(2);
            var transition = OrderStateMachine.transition(order.getStatus(), event);
            BigDecimal filled = change.filledQty();
            if (transition.guard() == TransitionGuard.FILL_PROGRESS
                    && (filled == null || filled.compareTo(order.getFilledQty()) <= 0)) {
                return false;
            }
            order.setStatus(transition.to());
            if (filled != null && filled.compareTo(order.getFilledQty()) > 0) {
                order.setFilledQty(filled);
            }
            return true;
        });
        given(status.raiseFilledQty(any(), any(), any())).willAnswer(call -> {
            Order order = call.getArgument(0);
            BigDecimal filled = call.getArgument(1);
            if (filled.compareTo(order.getFilledQty()) <= 0) {
                return false;
            }
            order.setFilledQty(filled);
            return true;
        });
        given(fills.insertIfAbsent(any())).willReturn(1);
        recorded("0", "0");
    }

    Order stored(OrderStatus orderStatus, String filledQty) {
        Order order = new Order();
        order.setId(ID);
        order.setClientOrderId("ct-7");
        order.setSymbol("BTC/USD");
        order.setSide(com.cryptotrading.order.model.enums.OrderSide.BUY);
        order.setType(com.cryptotrading.order.model.enums.OrderType.LIMIT);
        order.setSource(com.cryptotrading.order.model.enums.OrderSource.MANUAL);
        order.setStatus(orderStatus);
        order.setFilledQty(new BigDecimal(filledQty));
        order.setVersion(1L);
        given(orders.selectForUpdate(ID)).willReturn(order);
        return order;
    }

    void recorded(String qty, String value) {
        given(fills.sumQty(anyLong())).willReturn(new BigDecimal(qty));
        given(fills.sumValue(anyLong())).willReturn(new BigDecimal(value));
    }

    static com.cryptotrading.alpaca.model.trading.Order snapshot(
            com.cryptotrading.alpaca.model.trading.OrderStatus status, String filledQty, @Nullable String avg) {
        return AlpacaOrders.of("ct-7", status, filledQty, avg);
    }

    OrderFill insertedFill() {
        ArgumentCaptor<OrderFill> fill = ArgumentCaptor.forClass(OrderFill.class);
        then(fills).should().insertIfAbsent(fill.capture());
        return fill.getValue();
    }

    @Test
    void aMissedFillIsRecordedAsOneFillForTheDifferenceAtTheMatchingPrice() {
        // 0.004 at 50000 came on the stream; Alpaca reports 0.01 at an average of 50500.
        Order order = stored(OrderStatus.PARTIALLY_FILLED, "0.004");
        recorded("0.004", "200");

        TradeUpdateOutcome outcome = records.applySnapshot(
                ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.FILLED, "0.01", "50500"));

        assertThat(outcome).isEqualTo(TradeUpdateOutcome.APPLIED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.FILLED);
        OrderFill fill = insertedFill();
        assertThat(fill.getExecutionId()).isEqualTo("recovered-7-0.01");
        assertThat(fill.getQty()).isEqualByComparingTo("0.006");
        // (0.01 x 50500 - 200) / 0.006: the two fills add up to Alpaca's average.
        assertThat(fill.getPrice()).isEqualByComparingTo("50833.333333333333333333");
        assertThat(fill.getFilledAt()).isEqualTo(Instant.parse("2026-12-08T09:59:30Z"));
        then(events).should().publishFill(order, new BigDecimal("0.006"), fill.getPrice());
    }

    @Test
    void aSnapshotBehindTheStoredFillChangesNothing() {
        stored(OrderStatus.PARTIALLY_FILLED, "0.006");
        recorded("0.006", "300");

        TradeUpdateOutcome outcome = records.applySnapshot(
                ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.PARTIALLY_FILLED, "0.004", "50000"));

        assertThat(outcome).isEqualTo(TradeUpdateOutcome.STALE);
        then(fills).should(never()).insertIfAbsent(any());
        then(events).shouldHaveNoInteractions();
    }

    @Test
    void aSnapshotThatMatchesTheRecordedFillsAddsNoFill() {
        stored(OrderStatus.FILLED, "0.01");
        recorded("0.01", "500");

        assertThat(records.applySnapshot(
                        ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.FILLED, "0.01", "50000")))
                .isEqualTo(TradeUpdateOutcome.STALE);

        then(fills).should(never()).insertIfAbsent(any());
    }

    @Test
    void anUnknownOrderCanceledAfterAPartialFillIsAcceptedFilledAndCanceledInOrder() {
        Order order = stored(OrderStatus.UNKNOWN, "0");

        TradeUpdateOutcome outcome = records.applySnapshot(
                ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.CANCELED, "0.004", "50000"));

        assertThat(outcome).isEqualTo(TradeUpdateOutcome.APPLIED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(order.getFilledQty()).isEqualByComparingTo("0.004");
        assertThat(insertedFill().getQty()).isEqualByComparingTo("0.004");
        InOrder sequence = inOrder(events);
        then(events).should(sequence).publish(order, OrderEventType.ACCEPTED);
        then(events).should(sequence).publishFill(eq(order), eq(new BigDecimal("0.004")), any());
        then(events).should(sequence).publish(order, OrderEventType.CANCELED);
    }

    @Test
    void anUnknownOrderAlpacaHasIsAccepted() {
        Order order = stored(OrderStatus.UNKNOWN, "0");

        assertThat(records.applySnapshot(
                        ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.NEW, "0", null)))
                .isEqualTo(TradeUpdateOutcome.APPLIED);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.ACCEPTED);
        then(events).should().publish(order, OrderEventType.ACCEPTED);
        then(fills).should(never()).insertIfAbsent(any());
    }

    @Test
    void anUnknownOrderAlpacaRejectedIsLeftForAPerson() {
        Order order = stored(OrderStatus.UNKNOWN, "0");

        assertThat(records.applySnapshot(
                        ID, snapshot(com.cryptotrading.alpaca.model.trading.OrderStatus.REJECTED, "0", null)))
                .isEqualTo(TradeUpdateOutcome.STALE);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.UNKNOWN);
        then(status).shouldHaveNoInteractions();
        then(events).shouldHaveNoInteractions();
    }

    @Test
    void aStreamFillAlreadyCoveredByARecoveredFillIsNotRecordedAgain() {
        // The poll recorded 0.01 (recovered); the late partial fill of 0.004 arrives on the stream.
        stored(OrderStatus.FILLED, "0.01");
        recorded("0.01", "500");

        TradeUpdateOutcome outcome = records.apply(ID, OrderEvent.PARTIAL_FILL, streamFill("exec-1", "0.004", "0.004"));

        assertThat(outcome).isEqualTo(TradeUpdateOutcome.STALE);
        then(fills).should(never()).insertIfAbsent(any());
        then(events).shouldHaveNoInteractions();
    }

    @Test
    void aStreamFillWithinTheCumulativeFillIsRecorded() {
        // fill (0.006, cumulative 0.01) before partial_fill (0.004): both fit under 0.01.
        Order order = stored(OrderStatus.FILLED, "0.01");
        recorded("0.006", "300");

        TradeUpdateOutcome outcome = records.apply(ID, OrderEvent.PARTIAL_FILL, streamFill("exec-1", "0.004", "0.004"));

        assertThat(outcome).isEqualTo(TradeUpdateOutcome.APPLIED);
        assertThat(insertedFill().getExecutionId()).isEqualTo("exec-1");
        then(events).should().publishFill(order, new BigDecimal("0.004"), new BigDecimal("50000"));
    }

    static TradeUpdate streamFill(String executionId, String qty, String cumulative) {
        var order = AlpacaOrders.of(
                "ct-7", com.cryptotrading.alpaca.model.trading.OrderStatus.PARTIALLY_FILLED, cumulative, "50000");
        return new TradeUpdate(
                TradeUpdateEvent.PARTIAL_FILL,
                "partial_fill",
                order,
                Instant.parse("2026-12-08T09:59:40Z"),
                executionId,
                new BigDecimal("50000"),
                new BigDecimal(qty),
                null,
                "{}");
    }
}
