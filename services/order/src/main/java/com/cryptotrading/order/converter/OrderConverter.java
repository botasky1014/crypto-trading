package com.cryptotrading.order.converter;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Order entity to API response. */
public final class OrderConverter {

    private OrderConverter() {}

    /**
     * The order as stored: amounts at the storage scale (18, like ledger's), so a fresh order and the same order read
     * back look the same.
     */
    public static OrderResponse toResponse(Order order) {
        BigDecimal filled = order.getFilledQty();
        return new OrderResponse(
                Objects.requireNonNull(order.getId()),
                Objects.requireNonNull(order.getClientOrderId()),
                Objects.requireNonNull(order.getSymbol()),
                Objects.requireNonNull(order.getSide()),
                Objects.requireNonNull(order.getType()),
                Objects.requireNonNull(order.getTif()),
                Objects.requireNonNull(order.getSource()),
                stored(order.getQty()),
                stored(order.getNotional()),
                stored(order.getLimitPrice()),
                Objects.requireNonNull(order.getStatus()),
                Objects.requireNonNull(stored(filled == null ? BigDecimal.ZERO : filled)),
                stored(order.getAvgFillPrice()),
                order.getRejectReason(),
                Objects.requireNonNull(order.getCreatedAt()));
    }

    private static @Nullable BigDecimal stored(@Nullable BigDecimal value) {
        return value == null ? null : value.setScale(Decimals.STORAGE_SCALE, RoundingMode.UNNECESSARY);
    }
}
