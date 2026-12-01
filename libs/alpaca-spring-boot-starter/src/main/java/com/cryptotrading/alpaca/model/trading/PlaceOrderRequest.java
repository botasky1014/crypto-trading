package com.cryptotrading.alpaca.model.trading;

import com.cryptotrading.alpaca.model.Symbol;
import java.math.BigDecimal;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Body of {@code POST /v2/orders} for a crypto market or limit order (design.md 2.1). Exactly one of
 * {@code qty} / {@code notional} is set; {@code limitPrice} only for limit orders. Null fields are not
 * sent; decimals are sent as plain strings.
 *
 * <p>Every project order carries a {@code clientOrderId} (at most 128 characters): it attributes fills to
 * users and makes the request safe to retry (design.md 5.3.3).
 */
public record PlaceOrderRequest(
        String symbol,
        OrderSide side,
        OrderType type,
        TimeInForce timeInForce,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        String clientOrderId) {

    public static final int MAX_CLIENT_ORDER_ID_LENGTH = 128;

    public PlaceOrderRequest {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(timeInForce, "timeInForce");
        if (type != OrderType.MARKET && type != OrderType.LIMIT) {
            throw new IllegalArgumentException("Only market and limit orders are supported, got " + type);
        }
        if (timeInForce == TimeInForce.UNRECOGNIZED) {
            throw new IllegalArgumentException("Crypto orders support gtc and ioc only");
        }
        if ((qty == null) == (notional == null)) {
            throw new IllegalArgumentException("Exactly one of qty and notional must be set");
        }
        if (type == OrderType.LIMIT && (limitPrice == null || notional != null)) {
            throw new IllegalArgumentException("A limit order needs qty and limitPrice");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw new IllegalArgumentException("A market order has no limitPrice");
        }
        if (clientOrderId.isBlank() || clientOrderId.length() > MAX_CLIENT_ORDER_ID_LENGTH) {
            throw new IllegalArgumentException(
                    "clientOrderId must have 1 to " + MAX_CLIENT_ORDER_ID_LENGTH + " characters");
        }
    }

    public static PlaceOrderRequest limit(
            Symbol symbol,
            OrderSide side,
            BigDecimal qty,
            BigDecimal limitPrice,
            TimeInForce timeInForce,
            String clientOrderId) {
        return new PlaceOrderRequest(
                symbol.value(), side, OrderType.LIMIT, timeInForce, qty, null, limitPrice, clientOrderId);
    }

    public static PlaceOrderRequest marketQty(
            Symbol symbol, OrderSide side, BigDecimal qty, TimeInForce timeInForce, String clientOrderId) {
        return new PlaceOrderRequest(
                symbol.value(), side, OrderType.MARKET, timeInForce, qty, null, null, clientOrderId);
    }

    /** Market order by amount of the quote currency (e.g. 50 USD of BTC). */
    public static PlaceOrderRequest marketNotional(
            Symbol symbol, OrderSide side, BigDecimal notional, TimeInForce timeInForce, String clientOrderId) {
        return new PlaceOrderRequest(
                symbol.value(), side, OrderType.MARKET, timeInForce, null, notional, null, clientOrderId);
    }
}
