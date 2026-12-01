package com.cryptotrading.alpaca.ratelimit;

/**
 * Two-level token bucket for the platform's Alpaca key, shared by every service instance (design.md
 * 5.6). Callers take a token before each Alpaca REST call and declare the priority; the Alpaca clients
 * report every 429 through {@link #onRateLimited()} themselves.
 */
public interface AlpacaRateLimiter {

    /**
     * A user's order (place or cancel): charges the user bucket and the global bucket, or neither.
     *
     * @param userId the user's ID (JWT {@code sub})
     */
    RateLimitDecision tryAcquireUserOrder(String userId);

    /**
     * A call without a user: {@link RateLimitPriority#ORDER} for system orders (e.g. the sell orders of an
     * account reset), {@link RateLimitPriority#SYSTEM_QUERY}, {@link RateLimitPriority#BACKGROUND}.
     * Charges the global bucket only.
     */
    RateLimitDecision tryAcquire(RateLimitPriority priority);

    /** Alpaca answered 429: empty the global bucket and reject every call for the freeze time. */
    void onRateLimited();
}
