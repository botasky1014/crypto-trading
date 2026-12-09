package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaCircuitOpenException;
import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitBucket;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The submit decisions with every collaborator mocked; the database and alpaca-mock are integration tests. */
class SubmitServiceImplTest {

    static final long ID = 42L;
    static final String USER = "user-1";
    static final UUID ALPACA_ID = UUID.fromString("0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f");
    static final RateLimitDecision ALLOWED = new RateLimitDecision(true, null, Duration.ZERO);

    final SubmitRecords records = mock(SubmitRecords.class);
    final OrderMapper orders = mock(OrderMapper.class);
    final AlpacaTradingApi alpaca = mock(AlpacaTradingApi.class);
    final AlpacaRateLimiter limiter = mock(AlpacaRateLimiter.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final SubmitServiceImpl service = new SubmitServiceImpl(
            records, orders, alpaca, limiter, new OrderProperties(), new OrderMetrics(meters), TraceContinuation.NONE);

    @BeforeEach
    void setUp() {
        given(records.claimDue(anyInt(), anyLong())).willReturn(List.of(ID));
        given(limiter.tryAcquireUserOrder(USER)).willReturn(ALLOWED);
        given(limiter.tryAcquire(RateLimitPriority.ORDER)).willReturn(ALLOWED);
        given(records.markSubmitting(any())).willReturn(true);
        given(records.accept(any(), anyString())).willReturn(true);
        given(records.reject(any(), anyString(), any())).willReturn(true);
        given(alpaca.placeOrder(any())).willReturn(alpacaOrder());
    }

    static Order order(OrderStatus status) {
        Order order = new Order();
        order.setId(ID);
        order.setClientOrderId("ct-42");
        order.setUserId(USER);
        order.setSymbol("BTC/USD");
        order.setSource(OrderSource.MANUAL);
        order.setType(OrderType.LIMIT);
        order.setSide(OrderSide.BUY);
        order.setTif(TimeInForce.GTC);
        order.setQty(new BigDecimal("0.001000000000000000"));
        order.setLimitPrice(new BigDecimal("45000.000000000000000000"));
        order.setStatus(status);
        order.setVersion(1L);
        return order;
    }

    static com.cryptotrading.alpaca.model.trading.Order alpacaOrder() {
        return new com.cryptotrading.alpaca.model.trading.Order(
                ALPACA_ID,
                "ct-42",
                "BTC/USD",
                "crypto",
                com.cryptotrading.alpaca.model.trading.OrderSide.BUY,
                com.cryptotrading.alpaca.model.trading.OrderType.LIMIT,
                com.cryptotrading.alpaca.model.trading.TimeInForce.GTC,
                com.cryptotrading.alpaca.model.trading.OrderStatus.PENDING_NEW,
                new BigDecimal("0.001"),
                null,
                BigDecimal.ZERO,
                null,
                new BigDecimal("45000"),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    void stored(Order order) {
        given(orders.selectById(ID)).willReturn(order);
    }

    @Test
    void anAcceptedOrderIsSubmittedOnceWithItsClientOrderId() {
        stored(order(OrderStatus.FUNDS_FROZEN));

        assertThat(service.dispatchDue()).isEqualTo(1);

        ArgumentCaptor<PlaceOrderRequest> sent = ArgumentCaptor.forClass(PlaceOrderRequest.class);
        verify(alpaca).placeOrder(sent.capture());
        assertThat(sent.getValue().clientOrderId()).isEqualTo("ct-42");
        assertThat(sent.getValue().qty()).isEqualTo(new BigDecimal("0.001"));
        assertThat(sent.getValue().limitPrice()).isEqualTo(new BigDecimal("45000"));
        verify(records).markSubmitting(any());
        verify(records).accept(any(), eq(ALPACA_ID.toString()));
        assertThat(meters.get("order.submit.latency").timer().count()).isEqualTo(1);
    }

    @Test
    void theCallIsTimedEvenWhenTheLeaderAcceptedTheOrderFirst() {
        // The trade update (pending_new / new) moved it to ACCEPTED before the POST returned (P5-T11).
        Order order = order(OrderStatus.FUNDS_FROZEN);
        stored(order);
        org.mockito.BDDMockito.willReturn(false).given(records).accept(any(), any());

        service.dispatchDue();

        assertThat(meters.get("order.submit.latency").timer().count()).isEqualTo(1);
    }

    @Test
    void withoutATokenTheMessageWaitsAndNothingChanges() {
        stored(order(OrderStatus.FUNDS_FROZEN));
        given(limiter.tryAcquireUserOrder(USER))
                .willReturn(new RateLimitDecision(false, RateLimitBucket.USER, Duration.ofSeconds(3)));

        service.dispatchDue();

        verify(records).postpone(eq(ID), eq(3000L), anyString());
        verify(records, never()).markSubmitting(any());
        verifyNoInteractions(alpaca);
    }

    @Test
    void aVeryShortRetryAfterWaitsAtLeastTheMinimum() {
        stored(order(OrderStatus.FUNDS_FROZEN));
        given(limiter.tryAcquireUserOrder(USER))
                .willReturn(new RateLimitDecision(false, RateLimitBucket.GLOBAL, Duration.ofMillis(5)));

        service.dispatchDue();

        verify(records).postpone(eq(ID), eq(100L), anyString());
    }

    @Test
    void resetOrdersOnlyChargeTheGlobalBucket() {
        Order order = order(OrderStatus.FUNDS_FROZEN);
        order.setSource(OrderSource.RESET);
        stored(order);

        service.dispatchDue();

        verify(limiter).tryAcquire(RateLimitPriority.ORDER);
        verify(limiter, never()).tryAcquireUserOrder(anyString());
    }

    @Test
    void aRefusalIsRejectedWithTheHttpStatus() {
        stored(order(OrderStatus.FUNDS_FROZEN));
        given(alpaca.placeOrder(any()))
                .willThrow(new AlpacaRejectedException("POST /v2/orders", 403, 40310000L, "insufficient balance"));

        service.dispatchDue();

        verify(records).reject(any(), eq("ALPACA_403"), eq("insufficient balance"));
        verify(records, never()).accept(any(), anyString());
        assertThat(meters.get("trade.order.rejected")
                        .tag("reason", "ALPACA_403")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void timeoutsRateLimitsAndAnOpenCircuitMakeTheOrderUnknownWithoutAnotherPost() {
        RuntimeException[] failures = {
            new AlpacaUnavailableException("timeout"),
            new AlpacaRateLimitedException("POST /v2/orders", null, null),
            new AlpacaCircuitOpenException("open", new IllegalStateException())
        };
        for (RuntimeException failure : failures) {
            clearInvocations(records, alpaca);
            stored(order(OrderStatus.FUNDS_FROZEN));
            willThrow(failure).given(alpaca).placeOrder(any());

            service.dispatchDue();

            verify(alpaca).placeOrder(any());
            verify(records).uncertain(any(), anyString());
            verify(records, never()).reject(any(), anyString(), any());
        }
    }

    @Test
    void anOrderStillSubmittingWhenClaimedAgainBecomesUnknownWithoutAPost() {
        stored(order(OrderStatus.SUBMITTING));

        service.dispatchDue();

        verify(records).uncertain(any(), anyString());
        verifyNoInteractions(alpaca, limiter);
    }

    @Test
    void anOrderThatIsNoLongerFrozenIsNotSubmitted() {
        stored(order(OrderStatus.CANCELED));

        service.dispatchDue();

        verify(records).finish(eq(ID), anyString());
        verifyNoInteractions(alpaca, limiter);
    }

    @Test
    void anOrderChangedBeforeSubmittingIsNotSent() {
        stored(order(OrderStatus.FUNDS_FROZEN));
        given(records.markSubmitting(any())).willReturn(false);

        service.dispatchDue();

        verifyNoInteractions(alpaca);
    }

    @Test
    void anAcceptanceAfterTheOrderWasMadeUnknownStillAccepts() {
        Order unknown = order(OrderStatus.UNKNOWN);
        given(orders.selectById(ID)).willReturn(order(OrderStatus.FUNDS_FROZEN), unknown);
        given(records.accept(any(), anyString())).willReturn(false, true);

        service.dispatchDue();

        verify(records).accept(unknown, ALPACA_ID.toString());
    }

    @Test
    void marketOrdersAreSentByQuantityOrByNotional() {
        Order byQty = order(OrderStatus.FUNDS_FROZEN);
        byQty.setType(OrderType.MARKET);
        byQty.setTif(TimeInForce.IOC);
        byQty.setLimitPrice(null);
        PlaceOrderRequest qty = SubmitServiceImpl.request(byQty);
        assertThat(qty.qty()).isEqualTo(new BigDecimal("0.001"));
        assertThat(qty.notional()).isNull();
        assertThat(qty.limitPrice()).isNull();

        Order byNotional = order(OrderStatus.FUNDS_FROZEN);
        byNotional.setType(OrderType.MARKET);
        byNotional.setTif(TimeInForce.IOC);
        byNotional.setLimitPrice(null);
        byNotional.setQty(null);
        byNotional.setNotional(new BigDecimal("20.000000000000000000"));
        PlaceOrderRequest notional = SubmitServiceImpl.request(byNotional);
        assertThat(notional.notional()).isEqualTo(new BigDecimal("20"));
        assertThat(notional.qty()).isNull();
    }

    @Test
    void oneFailingMessageDoesNotStopTheBatch() {
        given(records.claimDue(anyInt(), anyLong())).willReturn(List.of(ID, 43L));
        given(orders.selectById(ID)).willThrow(new IllegalStateException("database"));
        Order other = order(OrderStatus.FUNDS_FROZEN);
        other.setId(43L);
        given(orders.selectById(43L)).willReturn(other);

        assertThat(service.dispatchDue()).isEqualTo(2);

        verify(alpaca).placeOrder(any());
    }

    @Test
    void anUnknownOrderIsResubmittedWithTheSameClientOrderIdAndAGlobalToken() {
        stored(order(OrderStatus.UNKNOWN));
        given(records.markResubmitting(any())).willReturn(true);

        assertThat(service.resubmit(ID)).isTrue();

        ArgumentCaptor<PlaceOrderRequest> sent = ArgumentCaptor.forClass(PlaceOrderRequest.class);
        verify(alpaca).placeOrder(sent.capture());
        assertThat(sent.getValue().clientOrderId()).isEqualTo("ct-42");
        verify(limiter).tryAcquire(RateLimitPriority.ORDER);
        verify(limiter, never()).tryAcquireUserOrder(anyString());
        verify(records).accept(any(), eq(ALPACA_ID.toString()));
    }

    @Test
    void aResubmissionAlpacaAlreadyHasGoesBackToUnknown() {
        stored(order(OrderStatus.UNKNOWN));
        given(records.markResubmitting(any())).willReturn(true);
        willThrow(new AlpacaRejectedException("POST /v2/orders", 422, 40010001L, "client_order_id must be unique"))
                .given(alpaca)
                .placeOrder(any());

        assertThat(service.resubmit(ID)).isTrue();

        verify(records).uncertain(any(), eq("duplicate client_order_id on resubmission"));
        verify(records, never()).reject(any(), anyString(), any());
    }

    @Test
    void aResubmissionAlpacaRefusesIsRejected() {
        stored(order(OrderStatus.UNKNOWN));
        given(records.markResubmitting(any())).willReturn(true);
        willThrow(new AlpacaRejectedException("POST /v2/orders", 403, 40310000L, "insufficient balance"))
                .given(alpaca)
                .placeOrder(any());

        service.resubmit(ID);

        verify(records).reject(any(), eq("ALPACA_403"), eq("insufficient balance"));
    }

    @Test
    void nothingIsResubmittedWithoutATokenOrWhenTheOrderIsNoLongerUnknown() {
        stored(order(OrderStatus.UNKNOWN));
        given(limiter.tryAcquire(RateLimitPriority.ORDER))
                .willReturn(new RateLimitDecision(false, RateLimitBucket.GLOBAL, Duration.ofSeconds(1)));
        assertThat(service.resubmit(ID)).isFalse();
        verify(records, never()).markResubmitting(any());

        given(limiter.tryAcquire(RateLimitPriority.ORDER)).willReturn(ALLOWED);
        given(records.markResubmitting(any())).willReturn(false);
        assertThat(service.resubmit(ID)).isFalse();

        stored(order(OrderStatus.ACCEPTED));
        assertThat(service.resubmit(ID)).isFalse();

        verifyNoInteractions(alpaca);
    }
}
