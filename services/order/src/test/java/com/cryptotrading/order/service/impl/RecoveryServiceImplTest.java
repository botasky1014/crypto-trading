package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RateLimitBucket;
import com.cryptotrading.alpaca.ratelimit.RateLimitDecision;
import com.cryptotrading.alpaca.ratelimit.RateLimitPriority;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.client.LedgerClient;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.service.CancelService;
import com.cryptotrading.order.service.SubmitService;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/** The recovery decisions with every collaborator mocked; the jobs against alpaca-mock are integration tests. */
class RecoveryServiceImplTest {

    static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    static final RateLimitDecision ALLOWED = new RateLimitDecision(true, null, Duration.ZERO);
    static final RateLimitDecision DENIED = new RateLimitDecision(false, RateLimitBucket.GLOBAL, Duration.ofSeconds(1));

    final OrderMapper orders = mock(OrderMapper.class);
    final TradeUpdateRecords snapshots = mock(TradeUpdateRecords.class);
    final OrderRecords orderRecords = mock(OrderRecords.class);
    final SubmitService submitService = mock(SubmitService.class);
    final CancelService cancels = mock(CancelService.class);
    final AlpacaTradingApi alpaca = mock(AlpacaTradingApi.class);
    final AlpacaRateLimiter limiter = mock(AlpacaRateLimiter.class);
    final LedgerClient ledger = mock(LedgerClient.class);
    final OrderProperties properties = new OrderProperties();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final RecoveryServiceImpl service;

    RecoveryServiceImplTest() {
        @SuppressWarnings("unchecked")
        ObjectProvider<Clock> clock = mock(ObjectProvider.class);
        given(clock.getIfAvailable(any())).willReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        service = new RecoveryServiceImpl(
                orders,
                snapshots,
                orderRecords,
                submitService,
                cancels,
                alpaca,
                limiter,
                ledger,
                properties,
                new OrderMetrics(meters),
                clock,
                TraceContinuation.NONE);
    }

    @BeforeEach
    void setUp() {
        given(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY)).willReturn(ALLOWED);
        given(snapshots.applySnapshot(anyLong(), any())).willReturn(TradeUpdateOutcome.APPLIED);
        given(snapshots.recoverUnknown(anyLong(), any())).willReturn(TradeUpdateOutcome.APPLIED);
    }

    static Order order(long id, OrderStatus status) {
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId("user-1");
        order.setStatus(status);
        return order;
    }

    static com.cryptotrading.alpaca.model.trading.Order reported(long id) {
        return AlpacaOrders.of(
                Order.clientOrderId(id), com.cryptotrading.alpaca.model.trading.OrderStatus.NEW, "0", null);
    }

    void unknown(Order... found) {
        given(orders.selectUnchangedSince(eq(List.of(OrderStatus.UNKNOWN)), any(), eq(0L), anyInt()))
                .willReturn(List.of(found));
    }

    @Test
    void unknownOrdersOlderThanFiveSecondsAreLookedUpByClientOrderId() {
        unknown(order(1, OrderStatus.UNKNOWN));
        var atAlpaca = reported(1);
        given(alpaca.getOrderByClientOrderId("ct-1")).willReturn(atAlpaca);

        assertThat(service.recoverUnknown()).isEqualTo(1);

        then(orders).should().selectUnchangedSince(List.of(OrderStatus.UNKNOWN), NOW.minusSeconds(5), 0L, 50);
        then(snapshots).should().recoverUnknown(1, atAlpaca);
        then(submitService).shouldHaveNoInteractions();
    }

    @Test
    void anUnknownOrderAlpacaDoesNotKnowIsResubmitted() {
        unknown(order(2, OrderStatus.UNKNOWN));
        given(alpaca.getOrderByClientOrderId("ct-2"))
                .willThrow(new AlpacaNotFoundException("GET /v2/orders:by_client_order_id", 40410000L, "not found"));

        service.recoverUnknown();

        then(submitService).should().resubmit(2);
        then(snapshots).shouldHaveNoInteractions();
    }

    @Test
    void aFailedQueryNeitherResubmitsNorChangesTheOrder() {
        unknown(order(3, OrderStatus.UNKNOWN), order(4, OrderStatus.UNKNOWN));
        given(alpaca.getOrderByClientOrderId("ct-3")).willThrow(new AlpacaUnavailableException("timeout"));
        given(alpaca.getOrderByClientOrderId("ct-4")).willReturn(reported(4));

        assertThat(service.recoverUnknown()).isEqualTo(2);

        then(submitService).shouldHaveNoInteractions();
        then(snapshots).should(never()).recoverUnknown(eq(3L), any());
        then(snapshots).should().recoverUnknown(eq(4L), any());
    }

    @Test
    void withoutASystemQueryTokenTheRoundEnds() {
        unknown(order(5, OrderStatus.UNKNOWN), order(6, OrderStatus.UNKNOWN));
        given(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY)).willReturn(ALLOWED, DENIED);

        assertThat(service.recoverUnknown()).isEqualTo(1);

        then(alpaca).should().getOrderByClientOrderId("ct-5");
        then(alpaca).should(never()).getOrderByClientOrderId("ct-6");
    }

    @Test
    void theOpenOrdersPollPagesThroughQuietOrders() {
        properties.getRecovery().setBatchSize(2);
        List<OrderStatus> open =
                List.of(OrderStatus.ACCEPTED, OrderStatus.PARTIALLY_FILLED, OrderStatus.CANCEL_REQUESTED);
        Instant quietSince = NOW.minus(Duration.ofMinutes(1));
        given(orders.selectUnchangedSince(open, quietSince, 0L, 2))
                .willReturn(List.of(order(10, OrderStatus.ACCEPTED), order(11, OrderStatus.PARTIALLY_FILLED)));
        given(orders.selectUnchangedSince(open, quietSince, 11L, 2))
                .willReturn(List.of(order(12, OrderStatus.CANCEL_REQUESTED)));
        given(alpaca.getOrderByClientOrderId(anyString())).willAnswer(call -> reported(1));

        assertThat(service.pollOpenOrders()).isEqualTo(2);
        assertThat(service.pollOpenOrders()).isEqualTo(1);
        // The short page was the end: from the start again.
        service.pollOpenOrders();

        then(orders).should(org.mockito.Mockito.times(2)).selectUnchangedSince(open, quietSince, 0L, 2);
        then(snapshots).should(org.mockito.Mockito.times(2)).applySnapshot(eq(10L), any());
        then(snapshots).should(org.mockito.Mockito.times(2)).applySnapshot(eq(11L), any());
        then(snapshots).should().applySnapshot(eq(12L), any());
    }

    @Test
    void anOpenOrderWithoutATokenIsPolledFirstNextTime() {
        properties.getRecovery().setBatchSize(2);
        given(orders.selectUnchangedSince(any(), any(), eq(0L), anyInt()))
                .willReturn(List.of(order(20, OrderStatus.ACCEPTED), order(21, OrderStatus.ACCEPTED)));
        given(alpaca.getOrderByClientOrderId(anyString())).willAnswer(call -> reported(1));
        given(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY)).willReturn(ALLOWED, DENIED);

        assertThat(service.pollOpenOrders()).isEqualTo(1);
        service.pollOpenOrders();

        then(orders).should().selectUnchangedSince(any(), any(), eq(20L), anyInt());
    }

    @Test
    void aStuckNewOrderIsRejectedOnlyAfterItsFreezeIsReleased() {
        given(orders.selectUnchangedSince(
                        eq(List.of(OrderStatus.NEW)), eq(NOW.minus(Duration.ofMinutes(1))), eq(0L), anyInt()))
                .willReturn(List.of(order(30, OrderStatus.NEW), order(31, OrderStatus.NEW)));
        given(ledger.release(30)).willReturn(true);
        given(ledger.release(31)).willReturn(false);
        given(orderRecords.rejectStuck(any(), anyString())).willReturn(true);

        assertThat(service.releaseStuckNew()).isEqualTo(1);

        then(orderRecords)
                .should()
                .rejectStuck(org.mockito.ArgumentMatchers.argThat(o -> o.getId() == 30), eq("LEDGER_UNAVAILABLE"));
        then(orderRecords)
                .should(never())
                .rejectStuck(org.mockito.ArgumentMatchers.argThat(o -> o.getId() == 31), anyString());
        then(alpaca).shouldHaveNoInteractions();
    }

    @Test
    void aCancelAlpacaDidNotGetIsSentAgain() {
        Order requested = order(40, OrderStatus.CANCEL_REQUESTED);
        Order pending = order(41, OrderStatus.CANCEL_REQUESTED);
        Order accepted = order(42, OrderStatus.ACCEPTED);
        given(orders.selectUnchangedSince(any(), any(), eq(0L), anyInt()))
                .willReturn(List.of(requested, pending, accepted));
        given(alpaca.getOrderByClientOrderId("ct-40")).willReturn(reported(40));
        given(alpaca.getOrderByClientOrderId("ct-41"))
                .willReturn(AlpacaOrders.of(
                        "ct-41", com.cryptotrading.alpaca.model.trading.OrderStatus.PENDING_CANCEL, "0", null));
        given(alpaca.getOrderByClientOrderId("ct-42")).willReturn(reported(42));
        given(cancels.resend(any())).willReturn(true);

        service.pollOpenOrders();

        then(cancels).should().resend(requested);
        then(cancels).should(never()).resend(pending);
        then(cancels).should(never()).resend(accepted);
    }

    @Test
    void theGaugesShowTheOrdersPerStatus() {
        given(orders.countGroupByStatus())
                .willReturn(java.util.List.of(
                        java.util.Map.of("status", "UNKNOWN", "orders", 3L),
                        java.util.Map.of("status", "FILLED", "orders", 12L)));

        service.refreshGauges();

        assertThat(meters.get("order.unknown.current").gauge().value()).isEqualTo(3.0);
        assertThat(meters.get("order.status.current")
                        .tag("status", "FILLED")
                        .gauge()
                        .value())
                .isEqualTo(12.0);
        // Statuses without orders are 0, not missing.
        assertThat(meters.get("order.status.current")
                        .tag("status", "ACCEPTED")
                        .gauge()
                        .value())
                .isZero();

        given(orders.countGroupByStatus()).willReturn(java.util.List.of());
        service.refreshGauges();
        assertThat(meters.get("order.unknown.current").gauge().value()).isZero();
    }
}
