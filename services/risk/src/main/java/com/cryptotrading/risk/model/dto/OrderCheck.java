package com.cryptotrading.risk.model.dto;

import com.cryptotrading.risk.model.enums.OrderSide;
import com.cryptotrading.risk.model.enums.OrderSource;
import com.cryptotrading.risk.model.enums.OrderType;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * An order to check, parsed from {@code CheckRequest}. Exactly one of {@code qty} and {@code notional} is set;
 * {@code limitPrice} is set for limit orders only. The values are not validated beyond parsing: R02 judges them.
 */
public record OrderCheck(
        String userId,
        String symbol,
        OrderSide side,
        OrderType type,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal notional,
        @Nullable BigDecimal limitPrice,
        OrderSource source) {}
