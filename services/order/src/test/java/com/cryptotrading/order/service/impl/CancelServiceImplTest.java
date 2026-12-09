package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitBucket;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.mybatis.fill.ActorProvider;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderIdempotencyMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.mapper.SubmitOutboxMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.OrderStatusService;
import com.cryptotrading.order.statemachine.OrderEvent;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** The cancel decisions with every collaborator mocked; the round trip with alpaca-mock is an integration test. */
class CancelServiceImplTest {

    static final long ID = 42;
    static final String ALICE = "alice";
    static final UUID ALPACA_ID = UUID.fromString("0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f");
    static final RateLimitDecision ALLOWED = new RateLimitDecision(true, null, Duration.ZERO);
    static final RateLimitDecision DENIED = new RateLimitDecision(false, RateLimitBucket.USER, Duration.ofSeconds(3));

    final OrderMapper orders = mock(OrderMapper.class);
    final OrderStatusService status = mock(OrderStatusService.class);
    final AlpacaTradingApi alpaca = mock(AlpacaTradingApi.class);
    final AlpacaRateLimiter limiter = mock(AlpacaRateLimiter.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    // The real row-lock step over the mocked mapper: selectForUpdate returns the locked row.
    final OrderRecords records = new OrderRecords(
            orders,
            mock(OrderIdempotencyMapper.class),
            mock(SubmitOutboxMapper.class),
            status,
            mock(ActorProvider.class),
            new StaticListableBeanFactory().getBeanProvider(Clock.class),
            TraceContinuation.NONE);
    final CancelServiceImpl service = new CancelServiceImpl(orders, records, alpaca, limiter, new OrderMetrics(meters));

    @BeforeEach
    void setUp() {
        given(limiter.tryAcquireUserOrder(anyString())).willReturn(ALLOWED);
        given(limiter.tryAcquire(any())).willReturn(ALLOWED);
        given(status.apply(any(), eq(OrderEvent.REQUEST_CANCEL), any())).willAnswer(call -> {
            Order order = call.getArgument(0);
            order.setStatus(OrderStatus.CANCEL_REQUESTED);
            return true;
        });
    }

    static Order order(String userId, OrderStatus orderStatus) {
        Order order = new Order();
        order.setId(ID);
        order.setClientOrderId("ct-42");
        order.setUserId(userId);
        order.setSymbol("BTC/USD");
        order.setSide(OrderSide.BUY);
        order.setType(OrderType.LIMIT);
        order.setTif(TimeInForce.GTC);
        order.setSource(OrderSource.MANUAL);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("43000"));
        order.setFilledQty(BigDecimal.ZERO);
        order.setStatus(orderStatus);
        order.setAlpacaOrderId(ALPACA_ID.toString());
        order.setVersion(3L);
        order.setCreatedAt(Instant.parse("2026-12-08T10:00:00Z"));
        return order;
    }

    Order stored(OrderStatus orderStatus) {
        Order order = order(ALICE, orderStatus);
        given(orders.selectById(ID)).willReturn(order);
        given(orders.selectForUpdate(ID)).willReturn(order);
        return order;
    }

    @Test
    void anOpenOrderIsMarkedCancelRequestedBeforeAlpacaIsCalled() {
        stored(OrderStatus.PARTIALLY_FILLED);

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        InOrder sequence = inOrder(limiter, status, alpaca);
        then(limiter).should(sequence).tryAcquireUserOrder(ALICE);
        then(status).should(sequence).apply(any(), eq(OrderEvent.REQUEST_CANCEL), any());
        then(alpaca).should(sequence).cancelOrder(ALPACA_ID);
        assertThat(meters.get("order.cancel")
                        .tag("result", "requested")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void someoneElsesOrderDoesNotExist() {
        given(orders.selectById(ID)).willReturn(order("mallory", OrderStatus.ACCEPTED));
        given(orders.selectForUpdate(ID)).willReturn(order("mallory", OrderStatus.ACCEPTED));

        assertThatThrownBy(() -> service.cancel(ALICE, ID))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
        assertThatThrownBy(() -> service.cancel(ALICE, 99))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
        then(status).shouldHaveNoInteractions();
        then(limiter).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @EnumSource(
            value = OrderStatus.class,
            names = {"NEW", "FUNDS_FROZEN", "SUBMITTING", "UNKNOWN", "FILLED", "CANCELED", "REJECTED_LOCAL"})
    void ordersNotAtAlpacaYetOrFinalAreNotCancelable(OrderStatus orderStatus) {
        stored(orderStatus);

        assertThatThrownBy(() -> service.cancel(ALICE, ID))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELABLE));
        then(limiter).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
    }

    @Test
    void aSecondCancelChangesNothing() {
        stored(OrderStatus.CANCEL_REQUESTED);

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        then(limiter).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
    }

    @Test
    void withoutATokenNothingChanges() {
        stored(OrderStatus.ACCEPTED);
        given(limiter.tryAcquireUserOrder(ALICE)).willReturn(DENIED);

        assertThatThrownBy(() -> service.cancel(ALICE, ID))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.TOO_MANY_REQUESTS));
        then(status).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
    }

    @Test
    void aFailedCallLeavesCancelRequestedForThePoll() {
        stored(OrderStatus.ACCEPTED);
        willThrow(new AlpacaUnavailableException("timeout")).given(alpaca).cancelOrder(ALPACA_ID);

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(meters.get("order.cancel")
                        .tag("result", "alpaca_failed")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void anOrderAlpacaCanNoLongerCancelIsLeftToTheReports() {
        // Filled at Alpaca before the cancel arrived: 422; the fill report moves it CANCEL_REQUESTED -> FILLED.
        stored(OrderStatus.ACCEPTED);
        willThrow(new AlpacaRejectedException(
                        "DELETE /v2/orders", 422, 42210000L, "order is already in \"filled\" state"))
                .given(alpaca)
                .cancelOrder(ALPACA_ID);

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(meters.get("order.cancel")
                        .tag("result", "not_cancelable_at_alpaca")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void aConcurrentFillIsSeenUnderTheRowLock() {
        Order first = order(ALICE, OrderStatus.ACCEPTED);
        Order locked = order(ALICE, OrderStatus.PARTIALLY_FILLED);
        given(orders.selectById(ID)).willReturn(first, locked);
        given(orders.selectForUpdate(ID)).willReturn(locked);

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        then(status).should().apply(eq(locked), eq(OrderEvent.REQUEST_CANCEL), any());
        then(alpaca).should().cancelOrder(ALPACA_ID);
    }

    @Test
    void anOrderFilledMeanwhileIsNotCanceled() {
        given(orders.selectById(ID)).willReturn(order(ALICE, OrderStatus.ACCEPTED));
        given(orders.selectForUpdate(ID)).willReturn(order(ALICE, OrderStatus.FILLED));

        assertThatThrownBy(() -> service.cancel(ALICE, ID))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_NOT_CANCELABLE));
        then(status).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
    }

    @Test
    void anOrderAcceptedMeanwhileIsLeftToThePoll() {
        // Read SUBMITTING (no token taken), ACCEPTED under the lock: CANCEL_REQUESTED, the poll sends the cancel.
        given(orders.selectById(ID)).willReturn(order(ALICE, OrderStatus.SUBMITTING));
        given(orders.selectForUpdate(ID)).willReturn(order(ALICE, OrderStatus.ACCEPTED));

        assertThat(service.cancel(ALICE, ID).status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);

        then(limiter).shouldHaveNoInteractions();
        then(alpaca).shouldHaveNoInteractions();
        assertThat(meters.get("order.cancel")
                        .tag("result", "deferred_to_poll")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void theResendTakesAGlobalOrderToken() {
        Order order = order(ALICE, OrderStatus.CANCEL_REQUESTED);

        assertThat(service.resend(order)).isTrue();
        then(limiter).should().tryAcquire(RateLimitPriority.ORDER);
        then(limiter).should(never()).tryAcquireUserOrder(anyString());
        then(alpaca).should().cancelOrder(ALPACA_ID);

        given(limiter.tryAcquire(RateLimitPriority.ORDER)).willReturn(DENIED);
        assertThat(service.resend(order)).isFalse();
        then(alpaca).should().cancelOrder(ALPACA_ID);
    }
}
