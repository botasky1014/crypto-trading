package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.api.ledger.BalanceResponse;
import org.jspecify.annotations.Nullable;

/** Audit snapshot of resource type {@code RECONCILE_DIFF} (P6-T04): the difference and PLATFORM's balance of it. */
public record ReconcileDiffSnapshot(
        ReconcileDiffView diff, @Nullable BalanceResponse platformBalance) {}
