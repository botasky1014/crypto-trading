package com.cryptotrading.ledger.projection.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What the read model takes from a {@code BalanceChanged} event of ledger.events (design.md 5.4.7): one balance of a
 * user after a posting. Built from the Kafka event, or from {@code ledger_entry} by the rebuild (same content).
 *
 * @param qtyDelta change of available + frozen
 * @param qtyAfter available + frozen after the posting
 * @param balanceVersion grows by one with every change of the balance; the read model skips versions it applied
 * @param entryType BALANCE_INIT, ALLOCATE, RECLAIM, FREEZE, UNFREEZE, TRADE, FEE, FEE_ADJUST, DUST, RECONCILE
 */
public record ProjectionEvent(
        String userId,
        String asset,
        BigDecimal qtyDelta,
        BigDecimal qtyAfter,
        long balanceVersion,
        UUID txId,
        String entryType,
        @Nullable String refType,
        @Nullable String refId,
        Instant occurredAt) {

    /** The quote asset of every pair and the currency of costs and values. */
    public static final String USD = "USD";

    /** PLATFORM's account: not part of the read model. */
    public static final String PLATFORM_USER_ID = "0";

    public static final String TRADE = "TRADE";
    public static final String FEE = "FEE";
    public static final String FEE_ADJUST = "FEE_ADJUST";
    public static final String DUST = "DUST";
    public static final String ALLOCATE = "ALLOCATE";
    public static final String RECLAIM = "RECLAIM";

    public boolean isUsd() {
        return USD.equals(asset);
    }
}
