package com.cryptotrading.order.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Columns written together with a status change; {@code null} leaves a column as it is.
 *
 * @param filledQty cumulative filled quantity as reported by Alpaca; the stored value never decreases
 * @param avgFillPrice average price of the cumulative fill
 * @param alpacaOrderId Alpaca's id of the order, once known
 * @param rejectReason risk rule (R01 ...), ledger error code or Alpaca's reason
 */
public record StatusChange(
        @Nullable BigDecimal filledQty,
        @Nullable BigDecimal avgFillPrice,
        @Nullable String alpacaOrderId,
        @Nullable String rejectReason) {

    private static final StatusChange NONE = new StatusChange(null, null, null, null);

    public static StatusChange none() {
        return NONE;
    }

    public static StatusChange fill(BigDecimal cumulativeQty, BigDecimal avgFillPrice) {
        return new StatusChange(cumulativeQty, avgFillPrice, null, null);
    }

    public static StatusChange accepted(String alpacaOrderId) {
        return new StatusChange(null, null, alpacaOrderId, null);
    }

    public static StatusChange rejected(String reason) {
        return new StatusChange(null, null, null, reason);
    }
}
