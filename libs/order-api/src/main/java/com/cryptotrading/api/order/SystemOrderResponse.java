package com.cryptotrading.api.order;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * A system order as it is now.
 *
 * @param status order's status (FUNDS_FROZEN, ACCEPTED, FILLED, REJECTED_LOCAL, ...)
 * @param finished the status is final (FILLED, CANCELED, EXPIRED, REJECTED, REJECTED_LOCAL): nothing changes any more
 * @param rejectReason for REJECTED_LOCAL / REJECTED
 */
public record SystemOrderResponse(
        long orderId,
        String status,
        boolean finished,
        @Nullable BigDecimal qty,
        BigDecimal filledQty,
        @Nullable String rejectReason) {}
