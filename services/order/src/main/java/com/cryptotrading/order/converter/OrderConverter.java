package com.cryptotrading.order.converter;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.order.model.dto.OrderFillResponse;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.entity.OrderFill;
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

    /** An execution; a fill recorded from Alpaca's cumulative fill is marked {@code recovered}. */
    public static OrderFillResponse toFillResponse(OrderFill fill) {
        return new OrderFillResponse(
                Objects.requireNonNull(stored(fill.getQty())),
                Objects.requireNonNull(stored(fill.getPrice())),
                Objects.requireNonNull(fill.getFilledAt()),
                Objects.requireNonNull(fill.getExecutionId()).startsWith(RECOVERED_PREFIX));
    }

    /** execution_id prefix of a fill recorded from Alpaca's cumulative fill (design.md 5.3.5). */
    public static final String RECOVERED_PREFIX = "recovered-";

    private static @Nullable BigDecimal stored(@Nullable BigDecimal value) {
        return value == null ? null : value.setScale(Decimals.STORAGE_SCALE, RoundingMode.UNNECESSARY);
    }
}
