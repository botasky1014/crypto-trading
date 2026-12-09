package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.mapper.AccountResetMapper;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.entity.AccountReset;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.model.enums.ResetStep;
import com.cryptotrading.account.model.enums.UserStatus;
import com.cryptotrading.common.audit.Audited;
import java.time.Clock;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The stored state of resets (P6-T07): one short transaction per step, so a reset continues where it stopped. Step
 * updates use the row version: an update that finds another version means another instance took the reset over, and
 * the caller stops ({@link StaleResetException}).
 */
@Service
public class ResetRecords {

    private final AccountResetMapper resets;
    private final UserProfileMapper profiles;
    private final Clock clock;

    public ResetRecords(AccountResetMapper resets, UserProfileMapper profiles, ObjectProvider<Clock> clock) {
        this.resets = resets;
        this.profiles = profiles;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /** The reset that was started, or the running one found instead. */
    public record Started(AccountReset reset, boolean created) {}

    /** Another instance updated the reset meanwhile (it took a stuck reset over); stop running it here. */
    public static class StaleResetException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        StaleResetException(long id) {
            super("Reset " + id + " was updated by another instance");
        }
    }

    /** Starts a reset (ACCOUNT_RESET, the start record); a running reset of the user is returned instead. */
    @Transactional
    @Audited(
            action = "ACCOUNT_RESET",
            resourceType = ResetSnapshots.ACCOUNT_RESET,
            resourceId = "#userId",
            reason = "'started'",
            failedWhen = "!#result.created()",
            errorCode = "'RESET_RUNNING'")
    public Started create(String userId, String beforeBalances) {
        AccountReset reset = new AccountReset();
        reset.setUserId(userId);
        reset.setStatus(ResetStatus.RUNNING);
        reset.setStep(ResetStep.SET_STATUS);
        reset.setBeforeBalances(beforeBalances);
        reset.setStartedAt(clock.instant());
        reset.setHeartbeatAt(clock.instant());
        if (resets.insertIfNoneRunning(reset) == 1) {
            return new Started(reset, true);
        }
        return new Started(Objects.requireNonNull(resets.selectLatest(userId)), false);
    }

    public @Nullable AccountReset get(long id) {
        return resets.selectById(id);
    }

    public @Nullable AccountReset latest(String userId) {
        return resets.selectLatest(userId);
    }

    public void heartbeat(long id) {
        resets.heartbeat(id, clock.instant());
    }

    /** SET_STATUS: the profile shows RESETTING too (the Redis key is set by the caller first). */
    @Transactional
    public void statusSet(AccountReset reset, String result) {
        UserProfile profile = Objects.requireNonNull(profiles.selectById(reset.getUserId()));
        profile.setStatus(UserStatus.RESETTING);
        profiles.updateById(profile);
        advance(reset, reset.getStep().next(), result);
    }

    /** The current step is done; the next one runs. */
    @Transactional
    public void advance(AccountReset reset, ResetStep next, String result) {
        reset.setStepResults(
                ResetJson.withResult(reset.getStepResults(), reset.getStep().name(), result));
        reset.setStep(next);
        reset.setLastError(null);
        update(reset);
    }

    /** A round of sells finished; the next round looks at the balances again. */
    @Transactional
    public void nextRound(AccountReset reset, String result) {
        reset.setStepResults(ResetJson.withResult(
                reset.getStepResults(), ResetStep.SELL_ASSETS.name() + "." + reset.getSellRound(), result));
        reset.setSellRound(reset.getSellRound() + 1);
        reset.setLastError(null);
        update(reset);
    }

    /** LEDGER_RESET: ledger's answer. */
    @Transactional
    public void ledgerReset(AccountReset reset, com.cryptotrading.api.ledger.FundingStatus status, String result) {
        reset.setFundingStatus(FundingStatus.valueOf(status.name()));
        advance(reset, reset.getStep().next(), result);
    }

    /**
     * FINISH (ACCOUNT_RESET, the finish record): the reset is done, the profile ACTIVE again with ledger's funding
     * status.
     */
    @Transactional
    @Audited(
            action = "ACCOUNT_RESET",
            resourceType = ResetSnapshots.ACCOUNT_RESET,
            resourceId = "#reset.userId",
            onBehalfOf = "#reset.userId",
            reason = "'finished'")
    public void finish(AccountReset reset) {
        reset.setStepResults(ResetJson.withResult(reset.getStepResults(), ResetStep.FINISH.name(), "done"));
        reset.setStatus(ResetStatus.DONE);
        reset.setStep(ResetStep.DONE);
        reset.setLastError(null);
        reset.setFinishedAt(clock.instant());
        update(reset);
        UserProfile profile = Objects.requireNonNull(profiles.selectById(reset.getUserId()));
        profile.setStatus(UserStatus.ACTIVE);
        FundingStatus funding = reset.getFundingStatus();
        if (funding != null) {
            profile.setFundingStatus(funding);
        }
        profiles.updateById(profile);
    }

    /** The step failed this time; it is tried again. */
    public void failed(long id, String error) {
        AccountReset reset = resets.selectById(id);
        if (reset != null && reset.getStatus() == ResetStatus.RUNNING) {
            reset.setLastError(error.length() > 2000 ? error.substring(0, 2000) : error);
            resets.updateById(reset);
        }
    }

    private void update(AccountReset reset) {
        if (resets.updateById(reset) != 1) {
            throw new StaleResetException(Objects.requireNonNull(reset.getId()));
        }
    }
}
