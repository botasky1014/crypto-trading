package com.cryptotrading.risk.model.enums;

/** Rule codes of design.md 5.5, returned as {@code CheckResponse.rule} and translated by the frontend. */
public enum RiskRule {
    /** The pair exists and can be traded. */
    R01,
    /** Quantity, price and amount match the pair's precision and minimums. */
    R02,
    /** Order amount at most Alpaca's limit. */
    R03,
    /** Limit price close enough to the reference price; market orders need a reference price. */
    R04,
    /** Orders per user per minute. */
    R05,
    /** Realized loss of the day (off until P7-T02). */
    R06,
    /** Share of one asset in the user's assets after a buy (off until P7-T02). */
    R07
}
