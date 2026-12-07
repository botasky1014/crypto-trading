package com.cryptotrading.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.BalanceFreezeMapper;
import com.cryptotrading.ledger.model.dto.OrderUpdate;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.entity.BalanceFreeze;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;

class OrderSettlementServiceImplTest {

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";

    final ConsumedEvents consumedEvents = mock(ConsumedEvents.class);
    final LedgerService ledger = mock(LedgerService.class);
    final BalanceFreezeMapper freezes = mock(BalanceFreezeMapper.class);
    final LedgerProperties properties = new LedgerProperties();
    final OrderSettlementServiceImpl service =
            new OrderSettlementServiceImpl(consumedEvents, ledger, freezes, properties);

    @BeforeEach
    void freshEvents() {
        given(consumedEvents.markConsumed(ArgumentMatchers.eq(OrderSettlementServiceImpl.CONSUMER), any()))
                .willReturn(true);
        given(freezes.selectByOrderIdForUpdate(anyLong())).willReturn(new BalanceFreeze());
    }

    @Test
    void partialBuyFillSettlesAndChargesTheFeeInTheBaseAsset() {
        assertThat(service.apply(fill(TradeSide.BUY, "PARTIALLY_FILLED", "0.001", "50000")))
                .isTrue();

        then(ledger)
                .should()
                .settleTrade(new TradeSettlement(
                        7, ALICE, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.001"), new BigDecimal("50000")));
        // 0.001 BTC x 0.25%
        then(ledger).should().chargeFee(7, ALICE, "BTC", new BigDecimal("0.000002500000000000"));
        then(ledger).should(never()).unfreeze(anyLong());
    }

    @Test
    void finalSellFillSettlesChargesTheFeeInTheQuoteAssetAndReleasesTheRest() {
        assertThat(service.apply(fill(TradeSide.SELL, "FILLED", "0.0123", "61234.56")))
                .isTrue();

        InOrder order = inOrder(ledger);
        then(ledger)
                .should(order)
                .settleTrade(new TradeSettlement(
                        7, ALICE, TradeSide.SELL, "BTC", "USD", new BigDecimal("0.0123"), new BigDecimal("61234.56")));
        // Proceeds 753.185088 USD x 0.25% = 1.88296272
        then(ledger).should(order).chargeFee(7, ALICE, "USD", new BigDecimal("1.882962720000000000"));
        then(ledger).should(order).unfreeze(7);
    }

    @Test
    void aFeeBelowTheSmallestUnitIsNotCharged() {
        // 0.000000000000000123 x 0.25% truncates to 0 at 18 decimals.
        service.apply(fill(TradeSide.BUY, "PARTIALLY_FILLED", "0.000000000000000123", "50000"));

        then(ledger).should().settleTrade(any());
        then(ledger).should(never()).chargeFee(anyLong(), any(), any(), any());
    }

    @Test
    void aZeroFeeRateChargesNothing() {
        properties.getFee().setEstimatedRate(BigDecimal.ZERO);

        service.apply(fill(TradeSide.BUY, "FILLED", "0.001", "50000"));

        then(ledger).should().settleTrade(any());
        then(ledger).should(never()).chargeFee(anyLong(), any(), any(), any());
        then(ledger).should().unfreeze(7);
    }

    @Test
    void finalStatesWithoutAFillReleaseTheFreeze() {
        for (String[] event : new String[][] {
            {"OrderRejected", "REJECTED"}, {"OrderCanceled", "CANCELED"}, {"OrderExpired", "EXPIRED"}
        }) {
            service.apply(update(event[0], event[1], TradeSide.BUY, null, null));
        }

        then(ledger).should(times(3)).unfreeze(7);
        then(ledger).should(never()).settleTrade(any());
        then(ledger).should(never()).chargeFee(anyLong(), any(), any(), any());
    }

    @Test
    void aFinalStateWithoutAFreezeChangesNothing() {
        given(freezes.selectByOrderIdForUpdate(7)).willReturn(null);

        assertThat(service.apply(update("OrderRejected", "REJECTED", TradeSide.BUY, null, null)))
                .isTrue();

        then(ledger).should(never()).unfreeze(anyLong());
    }

    @Test
    void aDuplicateEventChangesNothing() {
        given(consumedEvents.markConsumed(any(), any())).willReturn(false);

        assertThat(service.apply(fill(TradeSide.BUY, "FILLED", "0.001", "50000")))
                .isFalse();

        then(ledger).shouldHaveNoInteractions();
        then(freezes).shouldHaveNoInteractions();
    }

    @Test
    void aFillWithoutQuantityIsRefused() {
        assertThatThrownBy(() -> service.apply(update("OrderFilled", "FILLED", TradeSide.BUY, null, "50000")))
                .isInstanceOf(NullPointerException.class);
        then(ledger).shouldHaveNoInteractions();
    }

    private static OrderUpdate fill(TradeSide side, String status, String qty, String price) {
        return update("OrderFilled", status, side, qty, price);
    }

    private static OrderUpdate update(
            String eventType, String status, TradeSide side, @Nullable String qty, @Nullable String price) {
        return new OrderUpdate(
                UUID.randomUUID(),
                eventType,
                7,
                ALICE,
                "BTC/USD",
                side,
                status,
                qty == null ? null : new BigDecimal(qty),
                price == null ? null : new BigDecimal(price));
    }
}
