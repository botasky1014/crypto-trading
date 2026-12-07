package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.ReconcileDiffStatus;
import java.math.BigDecimal;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A reconciliation difference for the admin.
 *
 * @param diff remote − local: what a confirmation adds to PLATFORM's available balance (negative takes away)
 * @param lastSeenAt the last run that still found it
 * @param reason the admin's reason, once confirmed
 * @param confirmedBy the admin who confirmed it
 */
public record ReconcileDiffView(
        long id,
        String asset,
        BigDecimal localTotal,
        BigDecimal remoteTotal,
        BigDecimal diff,
        ReconcileDiffStatus status,
        Instant detectedAt,
        Instant lastSeenAt,
        @Nullable String reason,
        @Nullable Instant confirmedAt,
        @Nullable String confirmedBy,
        @Nullable Instant resolvedAt) {}
