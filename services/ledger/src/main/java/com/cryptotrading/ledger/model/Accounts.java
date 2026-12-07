package com.cryptotrading.ledger.model;

/** Well-known accounts of the ledger (design.md 3.1). */
public final class Accounts {

    /**
     * PLATFORM: the money of the Alpaca account that is not allocated to any user. Users are identified by their
     * Keycloak sub (a UUID), so this id cannot collide.
     */
    public static final String PLATFORM_USER_ID = "0";

    /** The quote currency of every pair and the currency users are funded in. */
    public static final String USD = "USD";

    private Accounts() {}
}
