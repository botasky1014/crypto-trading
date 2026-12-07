package com.cryptotrading.order.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderType;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** The four kinds of order of design.md 5.4.3 (max fee 25 bp, slippage buffer 1%). */
class FreezeCalculatorTest {

    final FreezeCalculator calculator = new FreezeCalculator(new OrderProperties());
    final AtomicInteger priceReads = new AtomicInteger();

    static Order order(
            OrderSide side, OrderType type, @Nullable String qty, @Nullable String notional, @Nullable String limit) {
        Order order = new Order();
        order.setSymbol("BTC/USD");
        order.setSide(side);
        order.setType(type);
        order.setQty(qty == null ? null : new BigDecimal(qty));
        order.setNotional(notional == null ? null : new BigDecimal(notional));
        order.setLimitPrice(limit == null ? null : new BigDecimal(limit));
        return order;
    }

    FreezeAmount amount(Order order, @Nullable String bestAsk) {
        return calculator
                .amount(order, () -> {
                    priceReads.incrementAndGet();
                    return Optional.ofNullable(bestAsk).map(BigDecimal::new);
                })
                .orElseThrow();
    }

    @Test
    void limitBuyFreezesQuantityTimesLimitPricePlusFee() {
        FreezeAmount amount = amount(order(OrderSide.BUY, OrderType.LIMIT, "0.001", null, "50000"), "1");

        assertThat(amount.asset()).isEqualTo("USD");
        // 0.001 * 50000 * 1.0025
        assertThat(amount.amount()).isEqualByComparingTo("50.125");
        assertThat(priceReads).hasValue(0);
    }

    @Test
    void marketBuyByNotionalFreezesNotionalPlusFee() {
        FreezeAmount amount = amount(order(OrderSide.BUY, OrderType.MARKET, null, "20", null), null);

        assertThat(amount.asset()).isEqualTo("USD");
        assertThat(amount.amount()).isEqualByComparingTo("20.05");
        assertThat(priceReads).hasValue(0);
    }

    @Test
    void marketBuyByQuantityFreezesAtTheBestAskWithSlippageAndFee() {
        FreezeAmount amount = amount(order(OrderSide.BUY, OrderType.MARKET, "0.001", null, null), "45000");

        // 0.001 * 45000 * 1.01 * 1.0025 = 45.5636250
        assertThat(amount.asset()).isEqualTo("USD");
        assertThat(amount.amount()).isEqualByComparingTo("45.563625");
        assertThat(priceReads).hasValue(1);
    }

    @Test
    void marketBuyByQuantityWithoutPriceHasNoAmount() {
        assertThat(calculator.amount(order(OrderSide.BUY, OrderType.MARKET, "0.001", null, null), Optional::empty))
                .isEmpty();
    }

    @Test
    void anySellFreezesTheQuantityOfTheBaseAsset() {
        for (OrderType type : OrderType.values()) {
            FreezeAmount amount =
                    amount(order(OrderSide.SELL, type, "0.25", null, type == OrderType.LIMIT ? "1" : null), "1");

            assertThat(amount.asset()).isEqualTo("BTC");
            assertThat(amount.amount()).isEqualByComparingTo("0.25");
        }
        assertThat(priceReads).hasValue(0);
    }

    @Test
    void buyAmountsAreRoundedUpToLedgersEighteenDecimals() {
        FreezeAmount amount = amount(order(OrderSide.BUY, OrderType.LIMIT, "0.000000001", null, "0.000000001"), null);

        assertThat(amount.amount().scale()).isEqualTo(18);
        // 1e-18 * 1.0025 rounded up
        assertThat(amount.amount()).isEqualByComparingTo("0.000000000000000002");
    }
}
