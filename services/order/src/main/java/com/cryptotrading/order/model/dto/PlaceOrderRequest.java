package com.cryptotrading.order.model.dto;

import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /api/orders} (design.md 5.3.2). Exactly one of {@code qty} and {@code notional}; {@code notional} only
 * for a market buy (design.md 5.4.3); {@code limitPrice} for limit orders only.
 *
 * @param symbol Alpaca format, e.g. {@code BTC/USD}
 * @param qty quantity of the base asset
 * @param notional USD amount of a market buy
 */
public record PlaceOrderRequest(
        @NotBlank String symbol,
        @NotNull OrderSide side,
        @NotNull OrderType type,
        @NotNull TimeInForce tif,
        @Nullable @Positive BigDecimal qty,
        @Nullable @Positive BigDecimal notional,
        @Nullable @Positive BigDecimal limitPrice) {}
