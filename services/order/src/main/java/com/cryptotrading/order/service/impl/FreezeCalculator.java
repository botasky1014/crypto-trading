package com.cryptotrading.order.service.impl;

import com.cryptotrading.order.config.OrderProperties;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Freeze amounts of design.md 5.4.3. Buys freeze the quote currency (USD) rounded up to ledger's 18 decimals:
 *
 * <ul>
 *   <li>limit buy: {@code qty × limit_price × (1 + max fee rate)}
 *   <li>market buy by notional: {@code notional × (1 + max fee rate)}
 *   <li>market buy by qty: {@code qty × best ask × (1 + slippage buffer) × (1 + max fee rate)}
 *   <li>any sell: {@code qty} of the base asset
 * </ul>
 */
@Component
class FreezeCalculator {

    static final String QUOTE_ASSET = "USD";
    private static final int LEDGER_SCALE = 18;

    private final OrderProperties properties;

    FreezeCalculator(OrderProperties properties) {
        this.properties = properties;
    }

    /**
     * The asset and amount to freeze for the order.
     *
     * @param buyReference best ask (else last price) for a market buy by quantity; only read for that kind
     * @return empty when a market buy by quantity has no reference price
     */
    Optional<FreezeAmount> amount(Order order, Supplier<Optional<BigDecimal>> buyReference) {
        String symbol = Objects.requireNonNull(order.getSymbol());
        if (order.getSide() == OrderSide.SELL) {
            return Optional.of(new FreezeAmount(baseAsset(symbol), Objects.requireNonNull(order.getQty())));
        }
        BigDecimal fee = BigDecimal.ONE.add(properties.getFreeze().getMaxFeeRate());
        BigDecimal notional = order.getNotional();
        if (notional != null) {
            return Optional.of(usd(notional.multiply(fee)));
        }
        BigDecimal qty = Objects.requireNonNull(order.getQty());
        if (order.getType() == OrderType.LIMIT) {
            return Optional.of(usd(
                    qty.multiply(Objects.requireNonNull(order.getLimitPrice())).multiply(fee)));
        }
        BigDecimal slippage = BigDecimal.ONE.add(properties.getFreeze().getSlippageBuffer());
        return buyReference
                .get()
                .map(ask -> usd(qty.multiply(ask).multiply(slippage).multiply(fee)));
    }

    static String baseAsset(String symbol) {
        int slash = symbol.indexOf('/');
        return slash > 0 ? symbol.substring(0, slash) : symbol;
    }

    private static FreezeAmount usd(BigDecimal amount) {
        return new FreezeAmount(QUOTE_ASSET, amount.setScale(LEDGER_SCALE, RoundingMode.UP));
    }
}
