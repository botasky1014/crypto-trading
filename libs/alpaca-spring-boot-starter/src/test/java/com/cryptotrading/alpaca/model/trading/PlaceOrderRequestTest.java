package com.cryptotrading.alpaca.model.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.cryptotrading.alpaca.model.Symbol;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class PlaceOrderRequestTest {

    private static final Symbol BTC = Symbol.parse("BTC/USD");

    @Test
    void factoriesBuildValidRequests() {
        PlaceOrderRequest limit =
                PlaceOrderRequest.limit(BTC, OrderSide.SELL, BigDecimal.ONE, BigDecimal.TEN, TimeInForce.IOC, "c-1");
        assertThat(limit.symbol()).isEqualTo("BTC/USD");
        assertThat(limit.type()).isEqualTo(OrderType.LIMIT);
        assertThat(limit.notional()).isNull();

        PlaceOrderRequest notional =
                PlaceOrderRequest.marketNotional(BTC, OrderSide.BUY, BigDecimal.TEN, TimeInForce.GTC, "c-2");
        assertThat(notional.qty()).isNull();
        assertThat(notional.limitPrice()).isNull();
    }

    @Test
    void qtyAndNotionalAreExclusive() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.MARKET,
                        TimeInForce.GTC,
                        BigDecimal.ONE,
                        BigDecimal.TEN,
                        null,
                        "c-1"))
                .withMessageContaining("Exactly one of qty and notional");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD", OrderSide.BUY, OrderType.MARKET, TimeInForce.GTC, null, null, null, "c-1"));
    }

    @Test
    void limitOrdersNeedQtyAndPrice() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD", OrderSide.BUY, OrderType.LIMIT, TimeInForce.GTC, BigDecimal.ONE, null, null, "c"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.LIMIT,
                        TimeInForce.GTC,
                        null,
                        BigDecimal.TEN,
                        BigDecimal.ONE,
                        "c"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.MARKET,
                        TimeInForce.GTC,
                        BigDecimal.ONE,
                        null,
                        BigDecimal.TEN,
                        "c"));
    }

    @Test
    void onlyMarketAndLimitWithGtcOrIoc() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.STOP_LIMIT,
                        TimeInForce.GTC,
                        BigDecimal.ONE,
                        null,
                        BigDecimal.TEN,
                        "c"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PlaceOrderRequest(
                        "BTC/USD",
                        OrderSide.BUY,
                        OrderType.MARKET,
                        TimeInForce.UNRECOGNIZED,
                        BigDecimal.ONE,
                        null,
                        null,
                        "c"));
    }

    @Test
    void clientOrderIdIsRequiredAndAtMost128Characters() {
        assertThatIllegalArgumentException()
                .isThrownBy(
                        () -> PlaceOrderRequest.marketQty(BTC, OrderSide.BUY, BigDecimal.ONE, TimeInForce.GTC, " "));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> PlaceOrderRequest.marketQty(
                        BTC, OrderSide.BUY, BigDecimal.ONE, TimeInForce.GTC, "x".repeat(129)));
        assertThat(PlaceOrderRequest.marketQty(BTC, OrderSide.BUY, BigDecimal.ONE, TimeInForce.GTC, "x".repeat(128))
                        .clientOrderId())
                .hasSize(128);
    }
}
