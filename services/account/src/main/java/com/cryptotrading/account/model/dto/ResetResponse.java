package com.cryptotrading.account.model.dto;

import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.model.enums.ResetStep;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A self-service reset (design.md 5.1.2).
 *
 * @param step the next step to run; DONE once finished
 * @param fundingStatus set once ledger reset the balances: INSUFFICIENT_PLATFORM_FUNDS leaves the user at 0 USD until
 *     an admin tops up
 */
public record ResetResponse(
        long resetId,
        ResetStatus status,
        ResetStep step,
        Instant startedAt,
        @Nullable Instant finishedAt,
        @Nullable FundingStatus fundingStatus) {}
