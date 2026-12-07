package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Outcome of the PLATFORM initialization.
 *
 * @param initialized {@code true} when this call wrote the opening balance, {@code false} when PLATFORM already had
 *     balances (nothing changed)
 * @param txId the posting's transaction id, when initialized
 * @param balances the opening balances written, when initialized
 */
public record PlatformInitResult(
        boolean initialized, @Nullable UUID txId, Map<String, BigDecimal> balances) {

    public static PlatformInitResult alreadyInitialized() {
        return new PlatformInitResult(false, null, Map.of());
    }
}
