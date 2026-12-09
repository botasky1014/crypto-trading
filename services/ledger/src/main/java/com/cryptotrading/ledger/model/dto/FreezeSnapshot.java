package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.ledger.model.enums.FreezeStatus;
import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * Audit snapshot of resource type {@code FREEZE} (P6-T04): the freeze of one order and the user's balance of the
 * frozen asset.
 */
public record FreezeSnapshot(
        long orderId,
        String userId,
        String asset,
        BigDecimal amount,
        BigDecimal consumed,
        BigDecimal released,
        FreezeStatus status,
        @Nullable BalanceResponse balance) {}
