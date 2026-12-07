package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.StatusChange;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.statemachine.IllegalTransitionException;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.cryptotrading.order.statemachine.TransitionGuard;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class OrderStatusServiceImplTest {

    static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

    final OrderMapper mapper = mock(OrderMapper.class);
    final OrderStatusServiceImpl service = new OrderStatusServiceImpl(
            mapper,
            () -> "system:order",
            new StaticListableBeanFactory(java.util.Map.of("clock", Clock.fixed(NOW, ZoneOffset.UTC)))
                    .getBeanProvider(Clock.class));

    static Order order(OrderStatus status, long version) {
        Order order = new Order();
        order.setId(7L);
        order.setStatus(status);
        order.setVersion(version);
        order.setFilledQty(new BigDecimal("0.4"));
        return order;
    }

    @Test
    void appliesTheTransitionAndUpdatesTheEntity() {
        given(mapper.transition(
                        eq(7L),
                        eq(3L),
                        eq(OrderStatus.SUBMITTING),
                        eq(OrderStatus.ACCEPTED),
                        eq(4),
                        eq(TransitionGuard.FORWARD),
                        isNull(),
                        isNull(),
                        eq("alpaca-1"),
                        isNull(),
                        eq(NOW),
                        eq("system:order")))
                .willReturn(1);
        Order order = order(OrderStatus.SUBMITTING, 3);

        assertThat(service.apply(order, OrderEvent.ACCEPT, StatusChange.accepted("alpaca-1")))
                .isTrue();

        assertThat(order.getStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(order.getVersion()).isEqualTo(4L);
        assertThat(order.getAlpacaOrderId()).isEqualTo("alpaca-1");
        assertThat(order.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void aStaleOrConcurrentUpdateLeavesTheEntityAlone() {
        given(mapper.transition(
                        anyLong(), anyLong(), any(), any(), anyInt(), any(), any(), any(), any(), any(), any(), any()))
                .willReturn(0);
        Order order = order(OrderStatus.ACCEPTED, 5);

        assertThat(service.apply(order, OrderEvent.FILL, StatusChange.fill(BigDecimal.ONE, BigDecimal.TEN)))
                .isFalse();

        assertThat(order.getStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(order.getVersion()).isEqualTo(5L);
    }

    @Test
    void anIllegalEventNeverReachesTheDatabase() {
        assertThatThrownBy(() -> service.apply(order(OrderStatus.FILLED, 9), OrderEvent.CANCEL, StatusChange.none()))
                .isInstanceOf(IllegalTransitionException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void aPartialFillWithoutQuantityIsAProgrammingError() {
        assertThatThrownBy(() -> service.apply(
                        order(OrderStatus.PARTIALLY_FILLED, 2), OrderEvent.PARTIAL_FILL, StatusChange.none()))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void theFilledQuantityOfTheEntityNeverDecreases() {
        given(mapper.transition(
                        anyLong(), anyLong(), any(), any(), anyInt(), any(), any(), any(), any(), any(), any(), any()))
                .willReturn(1);
        Order order = order(OrderStatus.ACCEPTED, 1);

        service.apply(order, OrderEvent.PARTIAL_FILL, StatusChange.fill(new BigDecimal("0.3"), BigDecimal.TEN));

        assertThat(order.getFilledQty()).isEqualByComparingTo("0.4");
    }
}
