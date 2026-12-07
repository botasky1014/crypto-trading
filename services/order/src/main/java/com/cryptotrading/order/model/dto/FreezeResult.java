package com.cryptotrading.order.model.dto;

import org.jspecify.annotations.Nullable;

/**
 * Answer of ledger to a freeze: frozen, refused with ledger's {@code code} (e.g. INSUFFICIENT_BALANCE, nothing
 * frozen), or unknown (ledger unreachable, timeout, 5xx: the freeze may or may not exist).
 */
public record FreezeResult(Outcome outcome, @Nullable String code) {

    public enum Outcome {
        FROZEN,
        REFUSED,
        UNKNOWN
    }
}
