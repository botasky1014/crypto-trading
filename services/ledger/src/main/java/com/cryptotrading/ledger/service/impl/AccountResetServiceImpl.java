package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.api.ledger.FundingStatus;
import com.cryptotrading.api.ledger.ResetAccountResponse;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.AccountResetService;
import com.cryptotrading.ledger.service.BalanceQueryService;
import com.cryptotrading.ledger.service.LedgerService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger part of an account reset (design.md 5.1.2, P6-T07). account calls it after cancelling the user's
 * orders and selling what could be sold. Whatever non-USD is still there (dust below the minimum order size, or what
 * could not be sold after the retries, decided 2026-12-09) goes to PLATFORM: all users share one Alpaca account, so
 * PLATFORM holds it there anyway. All entries reference {@code RESET:<resetId>}, which makes the call idempotent.
 * PLATFORM short of USD for the new allocation leaves the user at 0 USD (INSUFFICIENT_PLATFORM_FUNDS, as at opening).
 */
@Service
public class AccountResetServiceImpl implements AccountResetService {

    static final String REF_RESET = "RESET";

    private static final Logger log = LoggerFactory.getLogger(AccountResetServiceImpl.class);

    private final LedgerService ledger;
    private final OpeningAllocation allocation;
    private final AccountBalanceMapper balances;
    private final LedgerEntryMapper entries;
    private final BalanceQueryService queries;
    private final LedgerProperties properties;

    public AccountResetServiceImpl(
            LedgerService ledger,
            OpeningAllocation allocation,
            AccountBalanceMapper balances,
            LedgerEntryMapper entries,
            BalanceQueryService queries,
            LedgerProperties properties) {
        this.ledger = ledger;
        this.allocation = allocation;
        this.balances = balances;
        this.entries = entries;
        this.queries = queries;
        this.properties = properties;
    }

    @Override
    @Transactional
    public ResetAccountResponse reset(String userId, String resetId) {
        if (Accounts.PLATFORM_USER_ID.equals(userId)) {
            throw new BusinessException(LedgerErrorCode.INVALID_ACCOUNT, "PLATFORM is not a user account");
        }
        // PLATFORM first, then the user: the posting's lock order.
        List<AccountBalance> locked = balances.selectForUpdate(List.of(Accounts.PLATFORM_USER_ID, userId));
        List<AccountBalance> own =
                locked.stream().filter(b -> userId.equals(b.getUserId())).toList();
        if (own.isEmpty()) {
            throw new BusinessException(LedgerErrorCode.ACCOUNT_NOT_FOUND, "No account of user " + userId);
        }
        if (done(userId, resetId)) {
            return response(userId, resetId);
        }
        if (own.stream().anyMatch(b -> Decimals.isPositive(Objects.requireNonNull(b.getFrozen())))) {
            throw new BusinessException(
                    LedgerErrorCode.RESET_NOT_READY, "Balances of user " + userId + " are still frozen");
        }
        BigDecimal userUsd = BigDecimal.ZERO;
        for (AccountBalance balance : own) {
            String asset = Objects.requireNonNull(balance.getAsset());
            BigDecimal available = Objects.requireNonNull(balance.getAvailable());
            if (Accounts.USD.equals(asset)) {
                userUsd = available;
            } else if (Decimals.isPositive(available)) {
                ledger.dust(userId, asset, available, REF_RESET, resetId);
            }
        }
        ledger.reclaim(userId, REF_RESET, resetId);
        BigDecimal platformUsd = locked.stream()
                .filter(b -> Accounts.PLATFORM_USER_ID.equals(b.getUserId()) && Accounts.USD.equals(b.getAsset()))
                .map(b -> Objects.requireNonNull(b.getAvailable()))
                .findFirst()
                .orElse(BigDecimal.ZERO)
                .add(userUsd);
        BigDecimal amount = properties.getProvision().getAmount();
        if (Decimals.ge(platformUsd, amount)) {
            allocation.allocateAfterReset(userId, amount, resetId);
        } else {
            log.warn(
                    "Reset {} of user {}: PLATFORM has {} USD, the opening needs {}",
                    resetId,
                    userId,
                    platformUsd,
                    amount);
        }
        return response(userId, resetId);
    }

    /** Some entry of this reset exists: it ran already (a reset that moved nothing simply runs again). */
    private boolean done(String userId, String resetId) {
        return entries.exists(new LambdaQueryWrapper<LedgerEntry>()
                .eq(LedgerEntry::getUserId, userId)
                .eq(LedgerEntry::getRefType, REF_RESET)
                .eq(LedgerEntry::getRefId, resetId));
    }

    private ResetAccountResponse response(String userId, String resetId) {
        boolean allocated = entries.exists(new LambdaQueryWrapper<LedgerEntry>()
                .eq(LedgerEntry::getUserId, userId)
                .eq(LedgerEntry::getEntryType, EntryType.ALLOCATE)
                .eq(LedgerEntry::getRefType, REF_RESET)
                .eq(LedgerEntry::getRefId, resetId));
        return new ResetAccountResponse(
                userId,
                allocated ? FundingStatus.FUNDED : FundingStatus.INSUFFICIENT_PLATFORM_FUNDS,
                queries.balances(userId));
    }
}
