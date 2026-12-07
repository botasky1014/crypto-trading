package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of a freeze request.
 *
 * @param orderId the order
 * @param asset frozen asset
 * @param amount frozen amount
 * @param created {@code false} when the same freeze already existed (a retried request): nothing changed
 * @param posting the FREEZE posting, when created
 */
public record FreezeResult(
        long orderId,
        String asset,
        BigDecimal amount,
        boolean created,
        @Nullable PostingResult posting) {}
