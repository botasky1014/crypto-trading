package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.TradeSide;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What the ledger needs of an {@code order.events} message (design.md 5.4.4, P5-T05).
 *
 * @param eventType OrderAccepted, OrderRejected, OrderFilled, OrderCanceled or OrderExpired
 * @param status the order's status after the event (FILLED, CANCELED, EXPIRED, REJECTED are final)
 * @param filledQty the order's cumulative filled quantity after the event, as Alpaca reported it; may be ahead of
 *     the fills received so far when trade updates arrived out of order
 * @param fillQty quantity of this fill (OrderFilled only)
 * @param fillPrice price of this fill (OrderFilled only)
 */
public record OrderUpdate(
        UUID eventId,
        String eventType,
        long orderId,
        String userId,
        String symbol,
        TradeSide side,
        String status,
        BigDecimal filledQty,
        @Nullable BigDecimal fillQty,
        @Nullable BigDecimal fillPrice) {

    public static final String FILLED_EVENT = "OrderFilled";

    /** Whether the order reached a final state at Alpaca: whatever is still frozen for it is released. */
    public boolean isFinal() {
        return switch (status) {
            case "FILLED", "CANCELED", "EXPIRED", "REJECTED" -> true;
            default -> false;
        };
    }
}
