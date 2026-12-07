package com.cryptotrading.ledger.model.enums;

/** Which part of an account a ledger entry moves (design.md 5.4.1). */
public enum AccountType {
    /** Spendable balance ({@code account_balance.available}). */
    AVAILABLE,
    /** Balance frozen for open orders ({@code account_balance.frozen}). */
    FROZEN,
    /** Outside the platform: the counterpart of money entering or leaving the books (e.g. the opening balance). */
    EXTERNAL,
    /** Fees collected by PLATFORM. */
    FEE
}
