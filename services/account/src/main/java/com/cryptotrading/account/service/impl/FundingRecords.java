package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.mybatis.fill.ActorProvider;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The stored outcome of an account opening, audited as {@code ACCOUNT_PROVISION} (P6-T04). The call to ledger runs
 * outside any transaction ({@link FundingServiceImpl}); these short transactions record what it answered.
 */
@Service
public class FundingRecords {

    /** Error code of an opening that ledger could not do or answer (the profile stays PENDING). */
    static final String LEDGER_UNAVAILABLE = "LEDGER_UNAVAILABLE";

    private final UserProfileMapper profiles;
    private final ActorProvider actor;
    private final Clock clock;

    public FundingRecords(UserProfileMapper profiles, ActorProvider actor, ObjectProvider<Clock> clock) {
        this.profiles = profiles;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * Stores ledger's answer (once: only a PENDING profile changes). PLATFORM short of USD is recorded as a failure
     * with that code.
     *
     * @return true when this call changed the profile
     */
    @Transactional
    @Audited(
            action = "ACCOUNT_PROVISION",
            resourceType = ProfileSnapshots.USER_PROFILE,
            resourceId = "#userId",
            failedWhen = "#status.name() == 'INSUFFICIENT_PLATFORM_FUNDS'",
            errorCode = "#status.name()")
    public boolean settle(String userId, FundingStatus status) {
        return profiles.settleFunding(userId, status, clock.instant(), actor.currentActor()) == 1;
    }

    /** Ledger failed or did not answer: nothing changes (the next visit tries again), the attempt is recorded. */
    @Transactional
    @Audited(
            action = "ACCOUNT_PROVISION",
            resourceType = ProfileSnapshots.USER_PROFILE,
            resourceId = "#userId",
            failedWhen = "true",
            errorCode = "'" + LEDGER_UNAVAILABLE + "'")
    public void ledgerFailed(String userId) {
        // Only the audit record.
    }
}
