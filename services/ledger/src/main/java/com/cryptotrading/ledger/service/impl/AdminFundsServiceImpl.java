package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AllocateFundsResponse;
import com.cryptotrading.ledger.model.dto.PostingResult;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.service.AdminFundsService;
import com.cryptotrading.ledger.service.LedgerService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin top-up (P4-T06). Only users whose account was opened (balance rows exist) can get funds, so a mistyped id
 * does not create an account. Audited as FUNDS_ALLOCATE with the admin's reason (P6-T04).
 */
@Service
public class AdminFundsServiceImpl implements AdminFundsService {

    static final String REF_ADMIN = "ADMIN";

    private static final Logger log = LoggerFactory.getLogger(AdminFundsServiceImpl.class);

    private final LedgerService ledger;
    private final AccountBalanceMapper balances;

    public AdminFundsServiceImpl(LedgerService ledger, AccountBalanceMapper balances) {
        this.ledger = ledger;
        this.balances = balances;
    }

    @Override
    @Transactional
    @Audited(
            action = "FUNDS_ALLOCATE",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId",
            reason = "#reason")
    public AllocateFundsResponse allocate(String userId, BigDecimal amount, String reason, String adminId) {
        if (Accounts.PLATFORM_USER_ID.equals(userId)) {
            throw new BusinessException(LedgerErrorCode.INVALID_ACCOUNT, "PLATFORM is not a user account");
        }
        if (!balances.exists(new LambdaQueryWrapper<AccountBalance>().eq(AccountBalance::getUserId, userId))) {
            throw new BusinessException(LedgerErrorCode.ACCOUNT_NOT_FOUND, "User " + userId + " has no account")
                    .withProperty("userId", userId);
        }
        PostingResult posting = ledger.allocate(userId, amount, REF_ADMIN, adminId);
        log.info(
                "Admin {} allocated {} {} to user {} (tx {}): {}",
                adminId,
                amount.toPlainString(),
                Accounts.USD,
                userId,
                posting.txId(),
                reason);
        return new AllocateFundsResponse(userId, Accounts.USD, amount, posting.txId(), current(userId));
    }

    private List<BalanceResponse> current(String userId) {
        return balances
                .selectList(new LambdaQueryWrapper<AccountBalance>()
                        .eq(AccountBalance::getUserId, userId)
                        .orderByAsc(AccountBalance::getAsset))
                .stream()
                .map(b -> new BalanceResponse(
                        Objects.requireNonNull(b.getAsset()),
                        Objects.requireNonNull(b.getAvailable()),
                        Objects.requireNonNull(b.getFrozen())))
                .toList();
    }
}
