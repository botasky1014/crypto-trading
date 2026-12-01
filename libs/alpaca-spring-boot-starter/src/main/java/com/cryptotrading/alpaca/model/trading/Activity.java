package com.cryptotrading.alpaca.model.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * An account activity ({@code GET /v2/account/activities/{type}}). Trade activities ({@code FILL}) and
 * non-trade activities (for example {@code CFEE}, the crypto fee, design.md 5.4.5) share this record;
 * fields of the other kind are null.
 */
public record Activity(
        String id,
        String activityType,
        @Nullable String activitySubType,
        @Nullable LocalDate date,
        @Nullable Instant transactionTime,
        @Nullable String symbol,
        @Nullable BigDecimal qty,
        @Nullable BigDecimal price,
        @Nullable BigDecimal netAmount,
        @Nullable String side,
        @Nullable String orderId,
        @Nullable String orderStatus,
        @Nullable BigDecimal cumQty,
        @Nullable BigDecimal leavesQty,
        @Nullable String description,
        @Nullable String status) {

    /** Crypto fee, charged in the received asset and posted at the end of the day. */
    public static final String CRYPTO_FEE = "CFEE";

    /** Fee in USD. */
    public static final String FEE = "FEE";

    /** Order fill (partial or full). */
    public static final String FILL = "FILL";
}
