package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.client.LedgerClient;
import com.cryptotrading.account.client.ResetRedisClient;
import com.cryptotrading.account.config.ResetProperties;
import com.cryptotrading.account.exception.AccountErrorCode;
import com.cryptotrading.account.mapper.AccountResetMapper;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.dto.ResetInfoResponse;
import com.cryptotrading.account.model.dto.ResetResponse;
import com.cryptotrading.account.model.entity.AccountReset;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.reset.ResetSaga;
import com.cryptotrading.account.service.ResetService;
import com.cryptotrading.common.core.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

/**
 * Starts resets and hands them to {@link ResetSaga} (design.md 5.1.2, P6-T07). The interval lock (Redis
 * account:reset-lock:{userId}, {@code account.reset.interval}) is taken when a reset starts, so the next one is
 * allowed an interval after that start.
 */
@Service
public class ResetServiceImpl implements ResetService {

    private static final Logger log = LoggerFactory.getLogger(ResetServiceImpl.class);

    private final ResetRecords records;
    private final ResetSaga saga;
    private final ResetRedisClient redis;
    private final LedgerClient ledger;
    private final UserProfileMapper profiles;
    private final AccountResetMapper resets;
    private final ResetProperties properties;
    private final Clock clock;

    public ResetServiceImpl(
            ResetRecords records,
            ResetSaga saga,
            ResetRedisClient redis,
            LedgerClient ledger,
            UserProfileMapper profiles,
            AccountResetMapper resets,
            ResetProperties properties,
            ObjectProvider<Clock> clock) {
        this.records = records;
        this.saga = saga;
        this.redis = redis;
        this.ledger = ledger;
        this.profiles = profiles;
        this.resets = resets;
        this.properties = properties;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public ResetResponse start(String userId) {
        UserProfile profile = profiles.selectById(userId);
        if (profile == null || profile.getFundingStatus() == FundingStatus.PENDING) {
            throw new BusinessException(AccountErrorCode.ACCOUNT_NOT_OPENED, "The account is not opened yet");
        }
        AccountReset latest = records.latest(userId);
        if (latest != null && latest.getStatus() == ResetStatus.RUNNING) {
            return response(latest);
        }
        if (!redis.tryLock(userId, properties.getInterval())) {
            Instant next = nextAvailableAt(userId);
            throw new BusinessException(
                            AccountErrorCode.RESET_TOO_SOON,
                            "The account was reset recently; the next reset is possible at " + next)
                    .withProperty("nextAvailableAt", String.valueOf(next));
        }
        String before;
        try {
            before = ResetJson.balances(ledger.balances(userId));
        } catch (RestClientException e) {
            redis.unlock(userId);
            log.warn("Reset of user {} not started, ledger failed: {}", userId, e.toString());
            throw new BusinessException(AccountErrorCode.LEDGER_UNAVAILABLE, "Balances could not be read");
        }
        ResetRecords.Started started = records.create(userId, before);
        long id = Objects.requireNonNull(started.reset().getId());
        if (started.created()) {
            log.info("Reset {} of user {} started", id, userId);
            saga.launch(id);
        }
        return response(started.reset());
    }

    @Override
    public ResetInfoResponse info(String userId) {
        AccountReset latest = records.latest(userId);
        return new ResetInfoResponse(latest == null ? null : response(latest), nextAvailableAt(userId));
    }

    @Override
    public void resumeStuck() {
        Instant now = clock.instant();
        for (AccountReset reset : resets.selectStuck(now.minus(properties.getStuckAfter()))) {
            long id = Objects.requireNonNull(reset.getId());
            if (resets.claim(id, Objects.requireNonNull(reset.getHeartbeatAt()), now) == 1) {
                log.info("Reset {} of user {} stuck at {}: continuing it", id, reset.getUserId(), reset.getStep());
                saga.launch(id);
            }
        }
    }

    private @Nullable Instant nextAvailableAt(String userId) {
        return redis.lockRemaining(userId)
                .map(left -> clock.instant().plus(left))
                .orElse(null);
    }

    static ResetResponse response(AccountReset reset) {
        return new ResetResponse(
                Objects.requireNonNull(reset.getId()),
                reset.getStatus(),
                reset.getStep(),
                Objects.requireNonNull(reset.getStartedAt()),
                reset.getFinishedAt(),
                reset.getFundingStatus());
    }
}
