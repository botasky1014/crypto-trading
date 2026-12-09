package com.cryptotrading.auditit.service;

import com.cryptotrading.auditit.model.Wallet;
import java.math.BigDecimal;

public interface WalletService {

    Wallet create(String owner);

    Wallet deposit(long walletId, BigDecimal amount, String reason);

    Wallet depositFor(long walletId, BigDecimal amount, String owner);

    Wallet depositWithoutTransaction(long walletId, BigDecimal amount);

    Wallet depositOwnWallet(long walletId, BigDecimal amount, String userId);

    /** Withdraws when the balance covers it; otherwise stores the refusal in the note and returns false. */
    boolean withdraw(long walletId, BigDecimal amount);
}
