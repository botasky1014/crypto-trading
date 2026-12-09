package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.order.client.LedgerClient;
import com.cryptotrading.order.client.RiskClient;
import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderIdempotencyMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.dto.FreezeResult;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.dto.RiskVerdict;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.service.UserTradingGuard;
import com.cryptotrading.order.statemachine.OrderStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The Saga's decisions with every collaborator mocked; the database and network paths are integration tests. */
class OrderServiceImplTest {

    static final String USER = "user-1";
    static final UUID KEY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    final OrderRecords records = mock(OrderRecords.class);
    final OrderMapper orders = mock(OrderMapper.class);
    final OrderIdempotencyMapper idempotency = mock(OrderIdempotencyMapper.class);
    final UserTradingGuard guard = mock(UserTradingGuard.class);
    final RiskClient risk = mock(RiskClient.class);
    final LedgerClient ledger = mock(LedgerClient.class);
    final MarketPrices prices = mock(MarketPrices.class);
    final OrderServiceImpl service = new OrderServiceImpl(
            records,
            orders,
            idempotency,
            guard,
            risk,
            ledger,
            new FreezeCalculator(new OrderProperties()),
            prices,
            new OrderMetrics(new SimpleMeterRegistry()));

    @BeforeEach
    void setUp() {
        given(orders.nextId()).willReturn(42L);
        // Mockito answers 0 for a Long; an unknown key is null.
        given(idempotency.findOrderId(USER, KEY)).willReturn(null);
        given(guard.blockReason(eq(USER), any())).willReturn(Optional.empty());
        given(records.insertNew(any(), eq(KEY))).willAnswer(call -> {
            call.<Order>getArgument(0).setCreatedAt(Instant.parse("2026-12-07T12:00:00Z"));
            return true;
        });
        given(records.rejectNew(any(), anyString())).willAnswer(call -> {
            Order order = call.getArgument(0);
            order.setStatus(OrderStatus.REJECTED_LOCAL);
            order.setRejectReason(call.getArgument(1));
            return true;
        });
        given(records.markFrozen(any())).willAnswer(call -> {
            call.<Order>getArgument(0).setStatus(OrderStatus.FUNDS_FROZEN);
            return true;
        });
        given(risk.check(any())).willReturn(new RiskVerdict(RiskVerdict.Outcome.PASSED, null, ""));
        given(ledger.freeze(anyLong(), anyString(), any()))
                .willReturn(new FreezeResult(FreezeResult.Outcome.FROZEN, null));
    }

    static PlaceOrderRequest limit(OrderSide side, String qty, String price) {
        return new PlaceOrderRequest(
                "BTC/USD", side, OrderType.LIMIT, TimeInForce.GTC, new BigDecimal(qty), null, new BigDecimal(price));
    }

    OrderResponse place(PlaceOrderRequest request) {
        return service.place(USER, KEY, request, OrderSource.MANUAL);
    }

    @Test
    void aPassingOrderIsFrozenAndQueued() {
        OrderResponse response = place(limit(OrderSide.BUY, "0.001", "50000"));

        assertThat(response.orderId()).isEqualTo(42L);
        assertThat(response.clientOrderId()).isEqualTo("ct-42");
        assertThat(response.status()).isEqualTo(OrderStatus.FUNDS_FROZEN);
        // At the storage scale, like the order read back for a repeated key.
        assertThat(response.qty()).isEqualTo(new BigDecimal("0.001000000000000000"));
        assertThat(response.filledQty()).isEqualTo(new BigDecimal("0E-18"));
        verify(ledger).freeze(42L, USER, new FreezeAmount("USD", new BigDecimal("50.125000000000000000")));
        verify(records).markFrozen(any());
    }

    @Test
    void aKnownKeyReturnsTheFirstOrderWithoutDoingAnything() {
        given(idempotency.findOrderId(USER, KEY)).willReturn(7L);
        given(orders.selectById(7L)).willReturn(stored(7L, OrderStatus.FUNDS_FROZEN));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).orderId()).isEqualTo(7L);

        verify(records, never()).insertNew(any(), any());
        verifyNoInteractions(risk, ledger);
    }

    @Test
    void aConcurrentRequestWithTheSameKeyGetsTheWinnersOrder() {
        given(records.insertNew(any(), eq(KEY))).willReturn(false);
        given(idempotency.findOrderId(USER, KEY)).willReturn(null, 9L);
        given(orders.selectById(9L)).willReturn(stored(9L, OrderStatus.NEW));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).orderId()).isEqualTo(9L);
        verifyNoInteractions(risk, ledger);
    }

    @Test
    void aRiskRejectionEndsWithoutFreezing() {
        given(risk.check(any())).willReturn(new RiskVerdict(RiskVerdict.Outcome.REJECTED, "R04", "far"));

        OrderResponse response = place(limit(OrderSide.BUY, "0.001", "50000"));

        assertThat(response.status()).isEqualTo(OrderStatus.REJECTED_LOCAL);
        assertThat(response.rejectReason()).isEqualTo("R04");
        verifyNoInteractions(ledger);
    }

    @Test
    void noAnswerFromRiskEndsWithoutFreezing() {
        given(risk.check(any())).willReturn(new RiskVerdict(RiskVerdict.Outcome.UNAVAILABLE, null, "DEADLINE"));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).rejectReason()).isEqualTo("RISK_UNAVAILABLE");
        verifyNoInteractions(ledger);
    }

    @Test
    void aBlockedUserIsRejectedBeforeRisk() {
        given(guard.blockReason(USER, OrderSource.MANUAL)).willReturn(Optional.of("ACCOUNT_RESETTING"));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).rejectReason()).isEqualTo("ACCOUNT_RESETTING");
        verifyNoInteractions(risk, ledger);
    }

    @Test
    void r08RejectsALimitBuyAtOrAboveTheLowestOpenSell() {
        given(orders.lowestOpenSell("BTC/USD")).willReturn(new BigDecimal("50000"));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).rejectReason()).isEqualTo("R08");
        verifyNoInteractions(risk, ledger);
    }

    @Test
    void r08PassesALimitBuyBelowTheLowestOpenSell() {
        given(orders.lowestOpenSell("BTC/USD")).willReturn(new BigDecimal("50000.01"));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).status()).isEqualTo(OrderStatus.FUNDS_FROZEN);
    }

    @Test
    void r08RejectsALimitSellAtOrBelowTheHighestOpenBuy() {
        given(orders.highestOpenBuy("BTC/USD")).willReturn(new BigDecimal("50000"));

        assertThat(place(limit(OrderSide.SELL, "0.001", "50000")).rejectReason())
                .isEqualTo("R08");
        assertThat(place(limit(OrderSide.SELL, "0.001", "50000.01")).status()).isEqualTo(OrderStatus.FUNDS_FROZEN);
    }

    @Test
    void r08DoesNotLimitMarketOrders() {
        given(orders.lowestOpenSell(anyString())).willReturn(BigDecimal.ONE);
        given(prices.buyReference("BTC/USD")).willReturn(Optional.of(new BigDecimal("45000")));

        assertThat(place(new PlaceOrderRequest(
                                "BTC/USD",
                                OrderSide.BUY,
                                OrderType.MARKET,
                                TimeInForce.IOC,
                                new BigDecimal("0.001"),
                                null,
                                null))
                        .status())
                .isEqualTo(OrderStatus.FUNDS_FROZEN);
    }

    @Test
    void aMarketBuyByQuantityWithoutPriceIsRejected() {
        given(prices.buyReference("BTC/USD")).willReturn(Optional.empty());

        assertThat(place(new PlaceOrderRequest(
                                "BTC/USD",
                                OrderSide.BUY,
                                OrderType.MARKET,
                                TimeInForce.IOC,
                                new BigDecimal("0.001"),
                                null,
                                null))
                        .rejectReason())
                .isEqualTo("NO_REFERENCE_PRICE");
        verifyNoInteractions(ledger);
    }

    @Test
    void aRefusedFreezeRejectsWithLedgersCode() {
        given(ledger.freeze(anyLong(), anyString(), any()))
                .willReturn(new FreezeResult(FreezeResult.Outcome.REFUSED, "INSUFFICIENT_BALANCE"));

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).rejectReason()).isEqualTo("INSUFFICIENT_BALANCE");
        verify(records, never()).markFrozen(any());
        verify(ledger, never()).release(anyLong());
    }

    @Test
    void anUnknownFreezeIsReleasedBeforeRejecting() {
        given(ledger.freeze(anyLong(), anyString(), any()))
                .willReturn(new FreezeResult(FreezeResult.Outcome.UNKNOWN, null));
        given(ledger.release(42L)).willReturn(true);

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).rejectReason()).isEqualTo("LEDGER_UNAVAILABLE");
        verify(ledger).release(42L);
    }

    @Test
    void anUnknownFreezeThatCannotBeReleasedLeavesTheOrderNew() {
        given(ledger.freeze(anyLong(), anyString(), any()))
                .willReturn(new FreezeResult(FreezeResult.Outcome.UNKNOWN, null));
        given(ledger.release(42L)).willReturn(false);

        assertThat(place(limit(OrderSide.BUY, "0.001", "50000")).status()).isEqualTo(OrderStatus.NEW);
        verify(records, never()).rejectNew(any(), anyString());
    }

    @Test
    void aFailingLocalCommitReleasesTheFreeze() {
        willThrow(new IllegalStateException("database down")).given(records).markFrozen(any());

        place(limit(OrderSide.BUY, "0.001", "50000"));

        verify(ledger).release(42L);
    }

    @Test
    void invalidRequestsAreRefusedBeforeAnything() {
        PlaceOrderRequest[] invalid = {
            new PlaceOrderRequest(
                    "BTC/USD", OrderSide.BUY, OrderType.LIMIT, TimeInForce.GTC, BigDecimal.ONE, null, null),
            new PlaceOrderRequest(
                    "BTC/USD", OrderSide.BUY, OrderType.MARKET, TimeInForce.IOC, BigDecimal.ONE, null, BigDecimal.TEN),
            new PlaceOrderRequest(
                    "BTC/USD", OrderSide.BUY, OrderType.MARKET, TimeInForce.IOC, BigDecimal.ONE, BigDecimal.TEN, null),
            new PlaceOrderRequest("BTC/USD", OrderSide.BUY, OrderType.MARKET, TimeInForce.IOC, null, null, null),
            new PlaceOrderRequest(
                    "BTC/USD", OrderSide.SELL, OrderType.MARKET, TimeInForce.IOC, null, BigDecimal.TEN, null),
            new PlaceOrderRequest(
                    "BTC/USD", OrderSide.BUY, OrderType.LIMIT, TimeInForce.GTC, null, BigDecimal.TEN, BigDecimal.ONE),
            // More decimals than stored (would be rounded silently).
            limit(OrderSide.BUY, "0.0000000000000000001", "50000"),
            limit(OrderSide.BUY, "1", "50000.0000000000000000001")
        };
        for (PlaceOrderRequest request : invalid) {
            assertThatThrownBy(() -> place(request))
                    .as(request.toString())
                    .isInstanceOfSatisfying(
                            BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(OrderErrorCode.INVALID_ORDER));
        }
        verifyNoInteractions(records, risk, ledger);
    }

    @Test
    void theOrderSentToRiskCarriesTheRequest() {
        place(limit(OrderSide.BUY, "0.001", "50000"));

        ArgumentCaptor<Order> sent = ArgumentCaptor.forClass(Order.class);
        verify(risk).check(sent.capture());
        assertThat(sent.getValue().getUserId()).isEqualTo(USER);
        assertThat(sent.getValue().getSource()).isEqualTo(OrderSource.MANUAL);
        assertThat(sent.getValue().getLimitPrice()).isEqualByComparingTo("50000");
    }

    static Order stored(long id, OrderStatus status) {
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId(USER);
        order.setSymbol("BTC/USD");
        order.setSide(OrderSide.BUY);
        order.setType(OrderType.LIMIT);
        order.setTif(TimeInForce.GTC);
        order.setSource(OrderSource.MANUAL);
        order.setQty(new BigDecimal("0.001"));
        order.setLimitPrice(new BigDecimal("50000"));
        order.setStatus(status);
        order.setFilledQty(BigDecimal.ZERO);
        order.setCreatedAt(Instant.parse("2026-12-07T12:00:00Z"));
        return order;
    }
}
