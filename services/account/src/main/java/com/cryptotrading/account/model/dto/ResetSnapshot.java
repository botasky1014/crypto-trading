package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.model.enums.ResetStep;
import com.cryptotrading.api.ledger.BalanceResponse;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Audit snapshot of resource type {@code ACCOUNT_RESET} (resource id = user id, P6-T07): the user's latest reset and
 * the balances that matter for it: while a reset runs the balances from before it started, otherwise the current
 * ones (null when ledger could not be read).
 */
public record ResetSnapshot(
        String userId,
        @Nullable Long resetId,
        @Nullable ResetStatus status,
        @Nullable ResetStep step,
        @Nullable FundingStatus fundingStatus,
        @Nullable List<BalanceResponse> balances) {}
