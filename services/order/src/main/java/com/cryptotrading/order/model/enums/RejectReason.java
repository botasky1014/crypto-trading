package com.cryptotrading.order.model.enums;

/**
 * Reasons of REJECTED_LOCAL that order decides itself (stored in {@code orders.reject_reason}; translated by the
 * frontend). Risk rules (R01 ...) and ledger's error codes (INSUFFICIENT_BALANCE, ...) are stored as they come.
 */
public enum RejectReason {
    /** R08 (design.md 5.5): a limit order would cross an open opposite limit order of the platform. */
    R08,
    /** The user's account cannot trade now, or that could not be checked (Redis not readable, P6-T06). */
    TRADING_BLOCKED,
    /** The user's account is being reset (Redis account:status:{userId}, P6-T06); only the reset's orders pass. */
    ACCOUNT_RESETTING,
    /** risk could not be reached or did not answer in time; nothing was frozen. */
    RISK_UNAVAILABLE,
    /** A market buy by quantity has no best ask (and no last price) to compute the freeze from. */
    NO_REFERENCE_PRICE,
    /** ledger could not be reached; the freeze was released (or never made). */
    LEDGER_UNAVAILABLE
}
