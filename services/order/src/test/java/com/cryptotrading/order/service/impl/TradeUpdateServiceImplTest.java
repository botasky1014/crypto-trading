package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.OrderStatus;
import com.cryptotrading.alpaca.model.trading.OrderType;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.cryptotrading.common.observability.tracing.TraceContinuation;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.enums.TradeUpdateOutcome;
import com.cryptotrading.order.statemachine.OrderEvent;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class TradeUpdateServiceImplTest {

    final TradeUpdateRecords records = mock(TradeUpdateRecords.class);
    final OrderMetrics metrics = mock(OrderMetrics.class);
    final TradeUpdateServiceImpl service =
            new TradeUpdateServiceImpl(records, metrics, mock(OrderMapper.class), TraceContinuation.NONE);

    @ParameterizedTest
    @CsvSource({
        "NEW, ACCEPT",
        "PARTIAL_FILL, PARTIAL_FILL",
        "FILL, FILL",
        "CANCELED, CANCEL",
        "EXPIRED, EXPIRE",
        "REJECTED, REJECT"
    })
    void updatesThatMoveTheOrderGoToTheRecords(TradeUpdateEvent type, OrderEvent event) {
        TradeUpdate update = update(type, "ct-42");
        given(records.apply(42, event, update)).willReturn(TradeUpdateOutcome.APPLIED);

        assertThat(service.handle(update)).isEqualTo(TradeUpdateOutcome.APPLIED);

        then(metrics).should().tradeUpdate(type.name().toLowerCase(java.util.Locale.ROOT), TradeUpdateOutcome.APPLIED);
    }

    @ParameterizedTest
    @EnumSource(
            value = TradeUpdateEvent.class,
            names = {"PENDING_NEW", "ACCEPTED", "PENDING_CANCEL", "DONE_FOR_DAY", "REPLACED", "UNRECOGNIZED"})
    void otherUpdatesAreIgnored(TradeUpdateEvent type) {
        assertThat(service.handle(update(type, "ct-42"))).isEqualTo(TradeUpdateOutcome.IGNORED);

        then(records).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @CsvSource({"web-42", "ct-", "ct-x1", "CT-42", "ct-99999999999999999999"})
    void ordersOfOthersAreDropped(String clientOrderId) {
        assertThat(service.handle(update(TradeUpdateEvent.FILL, clientOrderId))).isEqualTo(TradeUpdateOutcome.FOREIGN);

        then(records).shouldHaveNoInteractions();
        then(metrics).should().tradeUpdate("fill", TradeUpdateOutcome.FOREIGN);
    }

    @Test
    void anUpdateWithoutAReadableOrderFails() {
        TradeUpdate update = new TradeUpdate(
                TradeUpdateEvent.FILL, "fill", null, null, null, null, null, null, "{\"event\":\"fill\"}");

        assertThat(service.handle(update)).isEqualTo(TradeUpdateOutcome.FAILED);
        then(records).should(never()).apply(anyLong(), any(), any());
    }

    @Test
    void anErrorIsCountedAndDoesNotEscape() {
        given(records.apply(eq(42L), any(), any())).willThrow(new IllegalStateException("database down"));

        assertThat(service.handle(update(TradeUpdateEvent.FILL, "ct-42"))).isEqualTo(TradeUpdateOutcome.FAILED);
        then(metrics).should().tradeUpdate("fill", TradeUpdateOutcome.FAILED);
    }

    private static TradeUpdate update(TradeUpdateEvent type, String clientOrderId) {
        var order = new com.cryptotrading.alpaca.model.trading.Order(
                UUID.randomUUID(),
                clientOrderId,
                "BTC/USD",
                "crypto",
                OrderSide.BUY,
                OrderType.LIMIT,
                TimeInForce.GTC,
                OrderStatus.NEW,
                new BigDecimal("0.01"),
                null,
                BigDecimal.ZERO,
                null,
                new BigDecimal("50000"),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
        String name = type.name().toLowerCase(java.util.Locale.ROOT);
        return new TradeUpdate(type, name, order, null, null, null, null, null, "{}");
    }
}
