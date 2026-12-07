package com.cryptotrading.risk.converter;

import com.cryptotrading.api.risk.CheckRequest;
import com.cryptotrading.api.risk.CheckResponse;
import com.cryptotrading.risk.model.dto.CheckResult;
import com.cryptotrading.risk.model.dto.OrderCheck;
import com.cryptotrading.risk.model.enums.OrderSide;
import com.cryptotrading.risk.model.enums.OrderSource;
import com.cryptotrading.risk.model.enums.OrderType;
import com.cryptotrading.risk.model.enums.RiskRule;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * gRPC messages to and from the model. A request that is not a well-formed order (missing fields, unknown enum
 * values, unparseable decimals, both or neither of qty and notional) is a caller error and raises {@link
 * IllegalArgumentException} (gRPC {@code INVALID_ARGUMENT}), not a rule rejection.
 */
@Component
public class CheckRequestConverter {

    public OrderCheck toOrderCheck(CheckRequest request) {
        String userId = required(request.getUserId(), "user_id");
        String symbol = required(request.getSymbol(), "symbol");
        OrderSide side = switch (request.getSide()) {
            case BUY -> OrderSide.BUY;
            case SELL -> OrderSide.SELL;
            default -> throw new IllegalArgumentException("side is required");
        };
        OrderType type = switch (request.getType()) {
            case MARKET -> OrderType.MARKET;
            case LIMIT -> OrderType.LIMIT;
            default -> throw new IllegalArgumentException("type is required");
        };
        switch (request.getTif()) {
            case GTC, IOC -> {}
            default -> throw new IllegalArgumentException("tif is required");
        }
        OrderSource source = switch (request.getSource()) {
            case MANUAL -> OrderSource.MANUAL;
            case STRATEGY -> OrderSource.STRATEGY;
            case RESET -> OrderSource.RESET;
            default -> throw new IllegalArgumentException("source is required");
        };
        BigDecimal qty = decimal(request.getQty(), "qty");
        BigDecimal notional = decimal(request.getNotional(), "notional");
        if ((qty == null) == (notional == null)) {
            throw new IllegalArgumentException("exactly one of qty and notional is required");
        }
        BigDecimal limitPrice = decimal(request.getLimitPrice(), "limit_price");
        if (type == OrderType.LIMIT && limitPrice == null) {
            throw new IllegalArgumentException("limit_price is required for a limit order");
        }
        if (type == OrderType.MARKET && limitPrice != null) {
            throw new IllegalArgumentException("limit_price is not allowed for a market order");
        }
        return new OrderCheck(userId, symbol, side, type, qty, notional, limitPrice, source);
    }

    public CheckResponse toResponse(CheckResult result) {
        RiskRule rule = result.rule();
        return CheckResponse.newBuilder()
                .setPassed(result.passed())
                .setRule(rule == null ? "" : rule.name())
                .setMessage(result.message())
                .build();
    }

    private static String required(String value, String field) {
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    private static @Nullable BigDecimal decimal(String value, String field) {
        if (value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " is not a decimal: " + value, e);
        }
    }
}
