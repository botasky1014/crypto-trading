package com.cryptotrading.alpaca.model.stream;

import com.cryptotrading.alpaca.model.trading.Order;
import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * One message of the trade updates stream ({@code stream = "trade_updates"}).
 *
 * @param eventName Alpaca's event name as received, also for {@link TradeUpdateEvent#UNRECOGNIZED}
 * @param order the order after the event; null only when it could not be read (see {@code raw})
 * @param price fill price ({@code fill} / {@code partial_fill})
 * @param qty filled quantity of this execution
 * @param positionQty position after the fill
 * @param raw the message as received
 */
public record TradeUpdate(
        TradeUpdateEvent event,
        String eventName,
        @Nullable Order order,
        @Nullable Instant timestamp,
        @Nullable String executionId,
        @Nullable BigDecimal price,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal positionQty,
        String raw) {}
