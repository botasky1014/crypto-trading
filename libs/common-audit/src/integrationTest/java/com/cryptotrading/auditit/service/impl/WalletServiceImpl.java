package com.cryptotrading.auditit.service.impl;

import com.cryptotrading.auditit.model.Wallet;
import com.cryptotrading.auditit.model.WalletErrorCode;
import com.cryptotrading.auditit.service.WalletService;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import java.math.BigDecimal;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audited operations; a negative amount fails after the balance was changed, so the change must roll back. */
@Service
public class WalletServiceImpl implements WalletService {

    private final JdbcTemplate jdbc;

    public WalletServiceImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    @Audited(action = "WALLET_CREATE", resourceType = "WALLET", resourceId = "#result?.id")
    public Wallet create(String owner) {
        Long id = jdbc.queryForObject(
                "INSERT INTO wallet (owner, balance, api_secret, note) VALUES (?, 100, 'sk-live-123', 'private note')"
                        + " RETURNING id",
                Long.class,
                owner);
        return find(Objects.requireNonNull(id));
    }

    @Override
    @Transactional
    @Audited(action = "FUNDS_ALLOCATE", resourceType = "WALLET", resourceId = "#walletId", reason = "#reason")
    public Wallet deposit(long walletId, BigDecimal amount, String reason) {
        return change(walletId, amount);
    }

    @Override
    @Transactional
    @Audited(action = "FUNDS_ALLOCATE", resourceType = "WALLET", resourceId = "#walletId", onBehalfOf = "#owner")
    public Wallet depositFor(long walletId, BigDecimal amount, String owner) {
        return change(walletId, amount);
    }

    @Override
    @Audited(action = "FUNDS_ALLOCATE", resourceType = "WALLET", resourceId = "#walletId")
    public Wallet depositWithoutTransaction(long walletId, BigDecimal amount) {
        return change(walletId, amount);
    }

    @Override
    @Transactional
    @Audited(action = "FUNDS_ALLOCATE", resourceType = "WALLET", resourceId = "#walletId")
    public Wallet depositOwnWallet(long walletId, BigDecimal amount, String userId) {
        if (!find(walletId).owner().equals(userId)) {
            throw new AccessDeniedException("Not your wallet");
        }
        return change(walletId, amount);
    }

    @Override
    @Transactional
    @Audited(
            action = "FUNDS_WITHDRAW",
            resourceType = "WALLET",
            resourceId = "#walletId",
            failedWhen = "!#result",
            errorCode = "'INSUFFICIENT_BALANCE'")
    public boolean withdraw(long walletId, BigDecimal amount) {
        if (find(walletId).balance().compareTo(amount) < 0) {
            jdbc.update("UPDATE wallet SET note = 'withdrawal refused' WHERE id = ?", walletId);
            return false;
        }
        jdbc.update("UPDATE wallet SET balance = balance - ? WHERE id = ?", amount, walletId);
        return true;
    }

    private Wallet change(long walletId, BigDecimal amount) {
        jdbc.update("UPDATE wallet SET balance = balance + ? WHERE id = ?", amount, walletId);
        if (amount.signum() < 0) {
            throw new BusinessException(WalletErrorCode.NEGATIVE_AMOUNT, "Amount must not be negative");
        }
        return find(walletId);
    }

    Wallet find(long walletId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT id, owner, balance, api_secret, note FROM wallet WHERE id = ?",
                (rs, n) -> new Wallet(
                        rs.getLong("id"),
                        rs.getString("owner"),
                        rs.getBigDecimal("balance"),
                        rs.getString("api_secret"),
                        rs.getString("note")),
                walletId));
    }
}
